package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.GlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.files.DeleteFileOverPeerRequest
import id.homebase.api.client.drives.upload.UpdateFileOverPeerRequest
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.Outbox
import id.homebase.core.config.FEED_APP
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostCommentContent
import id.homebase.core.feed.services.PostCommentsService
import id.homebase.core.feed.services.PostContent
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.threadRootId
import id.homebase.core.feed.services.threadRootIn
import io.ktor.client.request.HttpRequestData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class PostCommentsServiceTest {

    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias
    private val feedDrive = SystemDriveConstants.feedDrive.alias

    private lateinit var env: FeedTestEnv

    private fun runFeedTest(body: suspend TestScope.() -> Unit) = runTest {
        env = FeedTestEnv(this)
        env.login()
        advanceUntilIdle()
        try {
            body()
        } finally {
            env.close()
        }
    }

    @AfterTest
    fun teardown() {
        if (::env.isInitialized) runCatching { env.close() }
    }

    private fun service(driveQueryProvider: DriveQueryProvider = env.driveQueryProvider) = PostCommentsService(
        databaseManager = env.databaseManager,
        credentialsManager = env.credentialsManager,
        eventBus = env.eventBus,
        outboxSync = env.outboxSync,
        uploadService = env.uploadService,
        optimisticWriter = env.optimisticWriter,
        fileOps = env.fileOps,
        driveQueryProvider = driveQueryProvider,
        scope = env.scope,
        userPreferences = env.userPreferences,
        diskCache = env.peerCommentsDisk,
    )

    // A null senderOdinId keeps the over-peer comment load out of the picture.
    private fun ownPost(postId: Uuid) = FeedPostItem(
        id = postId,
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = channelDrive,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        payloads = emptyList(),
        caption = "",
        type = PostType.Tweet,
        channelId = channelDrive.toString(),
        slug = "",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = null,
        originalAuthor = null,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )

    private val postGtids = mutableMapOf<Uuid, Uuid>()

    // A Comment-file-system comment is addressed by its post's globalTransitId, which only a synced post has.
    private suspend fun seedPost(postId: Uuid, encrypted: Boolean = false) {
        val gtid = Uuid.random().also { postGtids[postId] = it }
        val content = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = postId.toString(),
                channelId = channelDrive.toString(),
                type = PostType.Tweet,
                caption = "host post",
                slug = "host-post",
            )
        )
        val file = HomebaseFile(
            fileId = Uuid.random(),
            driveId = channelDrive,
            serverFileIsEncrypted = encrypted,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 3 })),
            fileMetadata = FileMetadata(
                globalTransitId = gtid,
                created = UnixTimeUtc(1_000),
                updated = UnixTimeUtc(1_000),
                isEncrypted = false,
                versionTag = Uuid.random(),
                appData = AppFileMetaData(
                    uniqueId = postId,
                    fileType = FeedProtocol.PostFileType,
                    userDate = 1_000,
                    content = content,
                ),
            ),
            serverMetadata = ServerMetadata(),
        )
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = env.credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = channelDrive,
            fileHeaders = listOf(file),
            cursor = null,
        )
    }

    // Feed aggregation lands a followed author's post on the feed drive with no uniqueId, so it is
    // addressable only by its globalTransitId.
    private suspend fun seedFollowedPost(gtid: Uuid, author: OdinId) {
        val content = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = gtid.toString(),
                channelId = channelDrive.toString(),
                type = PostType.Tweet,
                caption = "followed post",
                slug = "followed-post",
            )
        )
        val file = HomebaseFile(
            fileId = Uuid.random(),
            driveId = feedDrive,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            fileMetadata = FileMetadata(
                globalTransitId = gtid,
                created = UnixTimeUtc(1_000),
                isEncrypted = false,
                originalAuthor = author,
                appData = AppFileMetaData(
                    fileType = FeedProtocol.PostFileType,
                    userDate = 1_000,
                    content = content,
                ),
            ),
            serverMetadata = ServerMetadata(),
        )
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = env.credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = feedDrive,
            fileHeaders = listOf(file),
            cursor = null,
        )
    }

    private suspend fun seedComment(
        commentId: Uuid,
        groupId: Uuid,
        body: String,
        referencedFile: GlobalTransitIdFileIdentifier? = null,
    ) {
        val content = OdinSystemSerializer.serialize(
            PostCommentContent(version = FeedProtocol.CommentVersion, body = body)
        )
        env.optimisticWriter.writeNewFile(
            driveId = channelDrive,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            unecryptedMetadata = UploadFileMetadata(
                allowDistribution = false,
                isEncrypted = false,
                appData = UploadAppFileMetaData(
                    uniqueId = commentId,
                    groupId = groupId,
                    fileType = FeedProtocol.CommentFileType,
                    content = content,
                ),
                referencedFile = referencedFile,
            ),
            originalRecipientCount = 0,
            fileSystemType = FileSystemType.Standard,
        )
    }

    @Test
    fun postComment_enqueuesCommentFileType801() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        val commentId = Uuid.random()
        service().postComment(
            postId = postId,
            body = "first comment",
            attachment = null,
            replyToCommentId = null,
            commentUniqueId = commentId,
        )
        advanceUntilIdle()

        val row = env.outboxRow(channelDrive, commentId)
        assertNotNull(row, "postComment must enqueue an upload for the comment")
        assertEquals(DriveOutboxUploader.UploadNewFile, row.uploadType)

        val request = OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())
        assertEquals(FeedProtocol.CommentFileType, request.metadata.appData.fileType)
        assertNull(request.metadata.appData.groupId)
    }

    @Test
    fun reply_keepsItsParentLocallyAndReferencesThePostWhenTheParentHasNoGlobalTransitId() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        val parentCommentId = Uuid.random()
        val replyId = Uuid.random()
        service().postComment(
            postId = postId,
            body = "a reply",
            attachment = null,
            replyToCommentId = parentCommentId,
            commentUniqueId = replyId,
        )
        advanceUntilIdle()

        val request = readRequest(channelDrive, replyId)
        assertEquals(FeedProtocol.CommentFileType, request.metadata.appData.fileType)
        assertNull(request.metadata.appData.groupId)
        assertEquals(postGtids.getValue(postId), request.metadata.referencedFile?.globalTransitId)
        val local = env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, replyId,
        )
        assertEquals(parentCommentId, local?.fileMetadata?.appData?.groupId, "local one-level threading")
    }

    @Test
    fun coldLoad_postWithNoComments_doesNotLeakOtherPostsComments() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)

        // QueryBatch reads an empty groupId set as "every comment on the drive", so a decoy on an
        // unrelated post is what catches the leak.
        val decoyPostId = Uuid.random()
        seedPost(decoyPostId)
        seedComment(Uuid.random(), groupId = decoyPostId, body = "comment on the OTHER post")
        advanceUntilIdle()

        val comments = service().commentsFor(ownPost(postId))
        advanceUntilIdle()

        assertEquals(
            emptyList(), awaitLoaded(comments),
            "a post with no comments must not surface another post's comments (cross-post leak)",
        )
    }

    @Test
    fun commentsFor_readsAsLoadingUntilTheColdLoadFinishes() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        val comments = service().commentsFor(ownPost(postId))
        assertNull(comments.value, "an unloaded thread must not read as an empty one")

        advanceUntilIdle()
        assertEquals(emptyList(), awaitLoaded(comments))
    }

    // The cold load's DB read completes off the test clock, so advanceUntilIdle alone can observe it unfinished.
    private suspend fun awaitLoaded(comments: StateFlow<List<PostCommentItem>?>): List<PostCommentItem> =
        withContext(Dispatchers.Default) { withTimeout(10_000) { comments.filterNotNull().first() } }

    @Test
    fun postComment_onUnencryptedPost_isUnencryptedAnonymous_onEncryptedPost_isEncrypted() =
        runFeedTest {
            val publicPostId = Uuid.random()
            seedPost(publicPostId, encrypted = false)
            val publicCommentId = Uuid.random()
            service().postComment(
                postId = publicPostId,
                body = "public comment",
                commentUniqueId = publicCommentId,
            )

            val privatePostId = Uuid.random()
            seedPost(privatePostId, encrypted = true)
            val privateCommentId = Uuid.random()
            service().postComment(
                postId = privatePostId,
                body = "private comment",
                commentUniqueId = privateCommentId,
            )
            advanceUntilIdle()

            val publicReq = readRequest(channelDrive, publicCommentId)
            assertFalse(
                publicReq.metadata.isEncrypted,
                "a comment on an unencrypted (public) post must be unencrypted",
            )
            assertEquals(
                SecurityGroupType.Anonymous.value,
                publicReq.metadata.accessControlList?.requiredSecurityGroup,
                "a comment on a public post must carry an Anonymous ACL",
            )

            val privateReq = readRequest(channelDrive, privateCommentId)
            assertTrue(
                privateReq.metadata.isEncrypted,
                "a comment on an encrypted post must be encrypted",
            )
        }

    @Test
    fun postComment_onFollowedPostAddressedByGlobalTransitId_uploadsToTheCommentGrantedChannelDriveForTheAuthor() =
        runFeedTest {
            val author = OdinId("author.example.com")
            val gtid = Uuid.random()
            seedFollowedPost(gtid, author)
            advanceUntilIdle()

            val commentId = Uuid.random()
            service().postComment(postId = gtid, body = "nice one", commentUniqueId = commentId)
            advanceUntilIdle()

            assertNull(
                env.outboxRow(feedDrive, commentId),
                "the feed drive grants no Comment permission, so the server answers 403",
            )
            assertEquals(
                DriveOutboxUploader.UploadNewFileOverPeer,
                env.outboxRow(channelDrive, commentId)?.uploadType,
                "a comment on someone else's post is written to their drive over peer, not left on ours",
            )
            val request = readRequest(channelDrive, commentId)
            assertEquals(
                listOf(author), request.transitOptions?.recipients,
                "the post author must be a recipient or the comment never reaches them",
            )
            assertEquals(FEED_APP.slug, request.app, "sent on Feed's own sign-in")
            assertTrue(request.metadata.allowDistribution)
            assertEquals(FileSystemType.Comment, request.fileSystemType)
            assertEquals(channelTarget, request.transitOptions?.remoteTargetDrive)
            assertEquals(
                GlobalTransitIdFileIdentifier(gtid, channelTarget),
                request.metadata.referencedFile,
            )
            assertFalse(
                request.metadata.isEncrypted,
                "a comment on a public followed post must stay unencrypted",
            )
            assertEquals(
                SecurityGroupType.Anonymous.value,
                request.metadata.accessControlList?.requiredSecurityGroup,
            )
        }

    private val channelTarget = TargetDrive(channelDrive, FeedProtocol.ChannelDriveType)

    @Test
    fun reply_onAFollowedPost_toOurOwnComment_referencesTheParentsGlobalTransitIdLikeTheWeb() = runFeedTest {
        val gtid = Uuid.random()
        seedFollowedPost(gtid, OdinId("author.example.com"))
        val parentId = Uuid.random()
        seedComment(parentId, groupId = gtid, body = "ours")
        val parentGtid = Uuid.random()
        stampGlobalTransitId(parentId, parentGtid)
        advanceUntilIdle()

        val replyId = Uuid.random()
        service().postComment(postId = gtid, body = "a reply", replyToCommentId = parentId, commentUniqueId = replyId)
        advanceUntilIdle()

        assertEquals(parentGtid, readRequest(channelDrive, replyId).metadata.referencedFile?.globalTransitId)
    }

    @Test
    fun replyToAReply_onAFollowedPost_referencesTheRootsGlobalTransitIdAndNestsUnderTheRoot() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val rootId = Uuid.random()
        val rootGtid = Uuid.random()
        val replyGtid = Uuid.random()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(
                PeerComment(rootId, groupId = gtid, body = "root", globalTransitId = rootGtid),
                PeerComment(Uuid.random(), groupId = rootGtid, body = "a reply", globalTransitId = replyGtid),
            ),
        )
        val service = service(host)
        val followed = ownPost(gtid).copy(senderOdinId = author, originalAuthor = author, globalTransitId = gtid)
        val comments = service.commentsFor(followed)
        advanceUntilIdle()
        val loaded = awaitLoaded(comments)
        val reply = loaded.single { it.globalTransitId == replyGtid }

        val answerId = Uuid.random()
        service.postComment(
            postId = gtid, body = "@author.example.com thanks", replyToCommentId = reply.threadRootId,
            replyToGlobalTransitId = reply.threadRootIn(loaded)?.globalTransitId, commentUniqueId = answerId,
        )
        advanceUntilIdle()

        assertEquals(rootGtid, readRequest(channelDrive, answerId).metadata.referencedFile?.globalTransitId)
        val answer = withContext(Dispatchers.Default) {
            withTimeout(10_000) { comments.filterNotNull().first { list -> list.any { it.id == answerId } } }
        }.single { it.id == answerId }
        assertEquals(rootId, answer.replyToId)
    }

    @Test
    fun reply_onAFollowedPost_toACommentWrittenOnTheWeb_referencesThatCommentsGlobalTransitId() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val parentId = Uuid.random()
        val parentGtid = Uuid.random()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(PeerComment(parentId, groupId = gtid, body = "theirs", globalTransitId = parentGtid)),
        )
        val service = service(host)
        val followed = ownPost(gtid).copy(
            driveId = feedDrive, senderOdinId = author, originalAuthor = author, globalTransitId = gtid,
        )
        val comments = service.commentsFor(followed)
        advanceUntilIdle()
        val parent = awaitLoaded(comments).single()

        val replyId = Uuid.random()
        service.postComment(
            postId = gtid, body = "a reply", replyToCommentId = parent.id,
            replyToGlobalTransitId = parent.globalTransitId, commentUniqueId = replyId,
        )
        advanceUntilIdle()

        assertEquals(parentGtid, readRequest(channelDrive, replyId).metadata.referencedFile?.globalTransitId)
    }

    @Test
    fun removeComment_onAFollowedPostComment_notSentYet_cancelsItsSend() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val commentId = Uuid.random()
        val service = service()
        service.postComment(postId = gtid, body = "oops", commentUniqueId = commentId)
        advanceUntilIdle()

        service.removeComment(commentId)
        advanceUntilIdle()

        assertEquals(0L, env.outboxCount(), "nothing is sent: the comment never left")
        assertNull(env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        ))
    }

    @Test
    fun removeComment_onAFollowedPostComment_beingSentNow_isRefusedAndKeepsItsSend() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val commentId = Uuid.random()
        val service = service()
        service.postComment(postId = gtid, body = "on its way", commentUniqueId = commentId)
        advanceUntilIdle()
        env.databaseManager.outbox.checkout()!!

        assertFailsWith<IllegalStateException> { service.removeComment(commentId) }
        advanceUntilIdle()

        assertEquals(1L, env.outboxCount(), "the send goes on")
        assertNotNull(env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        ))
    }

    // Tried, and back in the queue after its connection dropped: it may have landed with the reply lost.
    @Test
    fun removeComment_onAFollowedPostComment_triedOnce_isRefusedAndKeepsItsSend() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val commentId = Uuid.random()
        val service = service()
        service.postComment(postId = gtid, body = "maybe sent", commentUniqueId = commentId)
        advanceUntilIdle()
        val tried = env.databaseManager.outbox.checkout()!!
        env.databaseManager.outbox.checkInUncharged(checkOutStamp = tried.checkOutStamp!!, nextRunTime = 1L)

        assertFailsWith<IllegalStateException> { service.removeComment(commentId) }
        advanceUntilIdle()

        assertEquals(1L, env.outboxCount(), "the send stays queued")
        assertNotNull(env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        ))
    }

    // Its send is over with no globalTransitId kept (dropped, or its answer lost): the author's copy has our uniqueId.
    @Test
    fun removeComment_onAFollowedPostComment_sentWithoutItsGlobalTransitId_isDeletedByTheAuthorsCopy() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val commentId = Uuid.random()
        val commentGtid = Uuid.random()
        val service = service(peerCommentHost(env.credentialsManager, author, listOf(PeerComment(commentId, groupId = gtid, body = "sent", globalTransitId = commentGtid))))
        service.postComment(postId = gtid, body = "sent", commentUniqueId = commentId)
        advanceUntilIdle()
        env.databaseManager.outbox.removeIdle(channelDrive, commentId)

        service.removeComment(commentId)
        advanceUntilIdle()

        val delete = OdinSystemSerializer.deserialize<DeleteFileOverPeerRequest>(env.outboxRow(channelDrive, commentId)!!.json.decodeToString())
        assertEquals(commentGtid, delete.file.globalTransitId)
    }

    @Test
    fun removeComment_onAFollowedPostComment_whoseSendWasDropped_isRemovedHere() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        advanceUntilIdle()
        val commentId = Uuid.random()
        val service = service(peerCommentHost(env.credentialsManager, author, emptyList()))
        service.postComment(postId = gtid, body = "never arrived", commentUniqueId = commentId)
        advanceUntilIdle()
        env.databaseManager.outbox.removeIdle(channelDrive, commentId)

        service.removeComment(commentId)
        advanceUntilIdle()

        assertEquals(0L, env.outboxCount())
        assertNull(env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        ))
    }

    // Our comment on someone else's post once sent: the author's server holds it, ours only a placeholder with its gtid.
    private suspend fun TestScope.sentCommentOnAFollowedPost(
        author: OdinId,
        postGtid: Uuid,
        commentId: Uuid,
        commentGtid: Uuid,
        versionTag: Uuid,
    ): Pair<PostCommentsService, StateFlow<List<PostCommentItem>?>> {
        seedFollowedPost(postGtid, author)
        advanceUntilIdle()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(PeerComment(commentId, groupId = postGtid, body = "mine", globalTransitId = commentGtid, versionTag = versionTag)),
        )
        val service = service(host)
        service.postComment(postId = postGtid, body = "mine", commentUniqueId = commentId)
        advanceUntilIdle()
        env.databaseManager.outbox.removeIdle(channelDrive, commentId)
        stampGlobalTransitId(commentId, commentGtid)
        val followed = ownPost(postGtid).copy(
            driveId = feedDrive, senderOdinId = author, originalAuthor = author, globalTransitId = postGtid,
        )
        val comments = service.commentsFor(followed)
        advanceUntilIdle()
        assertEquals(listOf(commentId), awaitLoaded(comments).map { it.id })
        return service to comments
    }

    @Test
    fun followedPost_ourComment_isEditedOnTheAuthorsServerByItsGlobalTransitId() = runFeedTest {
        val author = OdinId("author.example.com")
        val commentId = Uuid.random()
        val commentGtid = Uuid.random()
        val versionTag = Uuid.random()
        val (service, comments) = sentCommentOnAFollowedPost(author, Uuid.random(), commentId, commentGtid, versionTag)

        service.updateComment(commentId, versionTag = null, body = "edited")
        advanceUntilIdle()

        val row = env.outboxRow(channelDrive, commentId)!!
        assertEquals(DriveOutboxUploader.UpdateFileOverPeer, row.uploadType)
        val update = OdinSystemSerializer.deserialize<UpdateFileOverPeerRequest>(row.json.decodeToString())
        assertEquals(author, update.owner)
        assertEquals(channelDrive, update.remoteDriveId, "the post's channel on the author's server")
        assertEquals(commentGtid, update.globalTransitId)
        assertEquals(FileSystemType.Comment, update.fileSystemType)
        assertEquals(FEED_APP.slug, update.app, "sent on Feed's own sign-in")
        assertEquals("edited", OdinSystemSerializer.deserialize<PostCommentContent>(update.content).body)
        assertEquals("edited", comments.value!!.single().body)
    }

    @Test
    fun followedPost_ourComment_isDeletedOnTheAuthorsServer() = runFeedTest {
        val author = OdinId("author.example.com")
        val commentId = Uuid.random()
        val commentGtid = Uuid.random()
        val versionTag = Uuid.random()
        val (service, comments) = sentCommentOnAFollowedPost(author, Uuid.random(), commentId, commentGtid, versionTag)

        service.removeComment(commentId)
        advanceUntilIdle()

        val row = drainOutbox().single()
        assertEquals(DriveOutboxUploader.DeleteFileOverPeer, row.uploadType)
        val delete = OdinSystemSerializer.deserialize<DeleteFileOverPeerRequest>(row.json.decodeToString())
        assertEquals(author, delete.owner)
        assertEquals(GlobalTransitIdFileIdentifier(commentGtid, channelTarget), delete.file)
        assertEquals(FileSystemType.Comment, delete.fileSystemType)
        assertEquals(FEED_APP.slug, delete.app, "sent on Feed's own sign-in")
        assertEquals(true, env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        )?.isSoftDeleted())
        assertEquals(emptyList(), comments.value)
    }

    @Test
    fun postComment_onOwnPost_isUploadedToTheCommentFileSystemReferencingThePost() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        val commentId = Uuid.random()
        service().postComment(postId = postId, body = "from samwise", commentUniqueId = commentId)
        advanceUntilIdle()

        assertEquals(
            DriveOutboxUploader.UploadNewFile,
            env.outboxRow(channelDrive, commentId)?.uploadType,
            "a comment on our own post is uploaded to our own drive",
        )
        val request = readRequest(channelDrive, commentId)
        assertEquals(FileSystemType.Comment, request.fileSystemType)
        assertNull(request.metadata.appData.groupId, "the Comment writer rejects a groupId")
        assertEquals(
            GlobalTransitIdFileIdentifier(postGtids.getValue(postId), channelTarget),
            request.metadata.referencedFile,
        )
    }

    @Test
    fun postComment_onOwnPost_keepsTheLocalRowStandardAndGroupedSoTheThreadRenders() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        val commentId = Uuid.random()
        service().postComment(postId = postId, body = "local", commentUniqueId = commentId)
        advanceUntilIdle()

        val local = env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            env.credentialsManager.requireActiveCredentials().getIdentityId(), channelDrive, commentId,
        )
        assertEquals(postId, local?.fileMetadata?.appData?.groupId)
    }

    @Test
    fun postComment_onEncryptedOwnPost_usesItsOwnKeyAndTheCommentFileSystem() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId, encrypted = true)
        advanceUntilIdle()

        val commentId = Uuid.random()
        service().postComment(postId = postId, body = "secret", commentUniqueId = commentId)
        advanceUntilIdle()

        val request = readRequest(channelDrive, commentId)
        assertEquals(FileSystemType.Comment, request.fileSystemType)
        assertFalse(request.withCommentedFileKey, "odin-core refuses a FileKey header outside a SelectiveShare drive")
        assertNull(request.metadata.appData.groupId)
        assertNotNull(request.metadata.referencedFile)
    }

    @Test
    fun postComment_withoutAGlobalTransitId_refusesInsteadOfWritingAnInvisibleComment() = runFeedTest {
        val postId = Uuid.random()
        env.optimisticWriter.writeNewFile(
            driveId = channelDrive,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            unecryptedMetadata = UploadFileMetadata(
                allowDistribution = true,
                isEncrypted = false,
                appData = UploadAppFileMetaData(uniqueId = postId, fileType = FeedProtocol.PostFileType),
            ),
            originalRecipientCount = 0,
            fileSystemType = FileSystemType.Standard,
        )
        advanceUntilIdle()

        val commentId = Uuid.random()
        assertFailsWith<IllegalStateException> {
            service().postComment(postId = postId, body = "too early", commentUniqueId = commentId)
        }
        assertNull(env.outboxRow(channelDrive, commentId))
    }

    // Sync pulls only the Standard file system, so others' comments on our post are read from our own drive.
    @Test
    fun ownPost_showsCommentsOthersWroteFromTheCommentFileSystemOfOurOwnDrive() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()
        val gtid = postGtids.getValue(postId)
        val commenter = OdinId("frodo.example.com")
        val parentId = Uuid.random()
        val parentGtid = Uuid.random()
        val replyId = Uuid.random()
        val requests = mutableListOf<HttpRequestData>()
        val host = peerCommentHost(
            env.credentialsManager, commenter,
            listOf(
                PeerComment(parentId, groupId = gtid, body = "lovely", globalTransitId = parentGtid),
                PeerComment(replyId, groupId = parentGtid, body = "agreed"),
            ),
            requests,
        )

        val self = env.credentialsManager.requireActiveCredentials().domain
        val comments = service(host).commentsFor(ownPost(postId).copy(globalTransitId = gtid, senderOdinId = self))
        advanceUntilIdle()

        val loaded = awaitLoaded(comments).associateBy { it.id }
        assertEquals(setOf(parentId, replyId), loaded.keys)
        assertNull(loaded.getValue(parentId).replyToId)
        assertEquals(parentId, loaded.getValue(replyId).replyToId)
        assertEquals(self, loaded.getValue(parentId).driveOwnerOdinId, "media is read by globalTransitId")
        assertTrue(requests.isNotEmpty())
        requests.forEach {
            assertFalse("/peer/" in it.url.encodedPath, "our own drive is queried directly")
            assertEquals(FileSystemType.Comment.name, it.headers["X-ODIN-FILE-SYSTEM-TYPE"])
        }
    }

    @Test
    fun ownPost_ourOwnCommentAndItsServerCopyShowOnce() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()
        val gtid = postGtids.getValue(postId)
        val commentId = Uuid.random()
        val self = env.credentialsManager.requireActiveCredentials().domain
        val host = peerCommentHost(
            env.credentialsManager, self, listOf(PeerComment(commentId, groupId = gtid, body = "server copy")),
        )
        val service = service(host)
        service.postComment(postId = postId, body = "mine", commentUniqueId = commentId)
        advanceUntilIdle()

        val comments = service.commentsFor(ownPost(postId).copy(globalTransitId = gtid))
        advanceUntilIdle()

        val only = awaitLoaded(comments).single()
        assertEquals(commentId, only.id)
        assertEquals("mine", only.body)
        assertNull(only.replyToId)
        assertNull(only.driveOwnerOdinId, "the local row, which reactions update, is shown whole")
    }

    // Sync never reads the Comment file system, so others' reactions on our comment are only on its server copy.
    @Test
    fun ownPost_ourOwnComment_showsTheReactionsOthersLeftOnItsServerCopy() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()
        val gtid = postGtids.getValue(postId)
        val commentId = Uuid.random()
        val heart = OdinSystemSerializer.serialize(ReactionContent("❤️"))
        val preview = ReactionSummary(reactions = mapOf(heart to ReactionEntry(heart, 2, heart)))
        val self = env.credentialsManager.requireActiveCredentials().domain
        val host = peerCommentHost(
            env.credentialsManager, self,
            listOf(PeerComment(commentId, groupId = gtid, body = "server copy", reactionPreview = preview)),
        )
        val service = service(host)
        service.postComment(postId = postId, body = "mine", commentUniqueId = commentId)
        advanceUntilIdle()

        val comments = service.commentsFor(ownPost(postId).copy(globalTransitId = gtid, senderOdinId = self))
        advanceUntilIdle()

        // A sync event for our own row can emit before the server copy is merged in.
        val only = withContext(Dispatchers.Default) {
            withTimeout(10_000) { comments.filterNotNull().first { it.singleOrNull()?.reactionPreview != null } }
        }.single()
        assertEquals("mine", only.body)
        assertEquals(preview, only.reactionPreview)
    }

    // Our own comment written on another device or the web: the loaded thread holds it, no local row does.
    private suspend fun TestScope.ownPostThreadWithOurCommentFromElsewhere(
        commentId: Uuid,
        versionTag: Uuid,
    ): Pair<PostCommentsService, StateFlow<List<PostCommentItem>?>> {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()
        val gtid = postGtids.getValue(postId)
        val self = env.credentialsManager.requireActiveCredentials().domain
        val host = peerCommentHost(
            env.credentialsManager, self,
            listOf(PeerComment(commentId, groupId = gtid, body = "from the web", versionTag = versionTag)),
        )
        val service = service(host)
        val comments = service.commentsFor(ownPost(postId).copy(globalTransitId = gtid, senderOdinId = self))
        advanceUntilIdle()
        assertEquals(listOf(commentId), awaitLoaded(comments).map { it.id })
        return service to comments
    }

    @Test
    fun ownPost_ourCommentWrittenElsewhere_isDeletedFromOurDrivesCommentFileSystem() = runFeedTest {
        val commentId = Uuid.random()
        val (service, comments) = ownPostThreadWithOurCommentFromElsewhere(commentId, Uuid.random())
        val serverFileId = comments.value!!.single().fileId

        service.removeComment(commentId)
        advanceUntilIdle()

        val delete = OdinSystemSerializer.deserialize<DeleteLocalFilesByFileIdRequest>(
            drainOutbox().single { it.uploadType == DriveOutboxUploader.DeleteFile }.json.decodeToString()
        )
        assertEquals(channelDrive, delete.driveId)
        assertEquals(listOf(serverFileId), delete.fileIds)
        assertEquals(FileSystemType.Comment, delete.fileSystemType)
        assertEquals(emptyList(), comments.value)
    }

    @Test
    fun ownPost_ourCommentWrittenElsewhere_isEditedOnOurDrivesCommentFileSystem() = runFeedTest {
        val commentId = Uuid.random()
        val versionTag = Uuid.random()
        val (service, comments) = ownPostThreadWithOurCommentFromElsewhere(commentId, versionTag)

        service.updateComment(commentId, versionTag, "edited")
        advanceUntilIdle()

        val update = OdinSystemSerializer.deserialize<UpdateFileByUniqueIdRequest>(
            env.outboxRow(channelDrive, commentId)!!.json.decodeToString()
        )
        assertEquals(FileSystemType.Comment, update.fileSystemType)
        assertNull(update.metadata.appData.groupId, "the Comment writer refuses a groupId")
        assertEquals(
            "edited",
            OdinSystemSerializer.deserialize<PostCommentContent>(update.metadata.appData.content!!).body,
        )
        assertEquals("edited", comments.value!!.single().body)
        // Once sent, the server has a new versionTag only a refetch brings; the old one would conflict.
        assertFailsWith<IllegalArgumentException> { service.updateComment(commentId, versionTag, "again") }
    }

    // The parent is only on the author's drive, so no local row leads from our reply to the post.
    @Test
    fun followedPost_ourReplyToACommentOnlyTheAuthorHas_isEditedAndDeletedOnTheAuthorsServer() = runFeedTest {
        val author = OdinId("author.example.com")
        val gtid = Uuid.random()
        seedFollowedPost(gtid, author)
        val parentId = Uuid.random()
        val replyId = Uuid.random()
        val parentGtid = Uuid.random()
        seedComment(replyId, groupId = parentId, body = "mine", referencedFile = GlobalTransitIdFileIdentifier(parentGtid, channelTarget))
        val versionTag = Uuid.random()
        val replyGtid = Uuid.random()
        stampGlobalTransitId(replyId, replyGtid)
        advanceUntilIdle()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(
                PeerComment(parentId, groupId = gtid, body = "theirs", globalTransitId = parentGtid),
                PeerComment(replyId, groupId = parentGtid, body = "mine", globalTransitId = replyGtid, versionTag = versionTag),
            ),
        )
        val service = service(host)
        val followed = ownPost(gtid).copy(
            driveId = feedDrive, senderOdinId = author, originalAuthor = author, globalTransitId = gtid,
        )
        val comments = service.commentsFor(followed)
        advanceUntilIdle()
        assertEquals(setOf(parentId, replyId), awaitLoaded(comments).map { it.id }.toSet())

        service.updateComment(replyId, versionTag = null, body = "edited")
        advanceUntilIdle()
        val update = OdinSystemSerializer.deserialize<UpdateFileOverPeerRequest>(
            env.outboxRow(channelDrive, replyId)!!.json.decodeToString()
        )
        assertEquals(author, update.owner)
        assertEquals(replyGtid, update.globalTransitId)

        service.removeComment(replyId)
        advanceUntilIdle()
        val delete = OdinSystemSerializer.deserialize<DeleteFileOverPeerRequest>(
            drainOutbox().single { it.uploadType == DriveOutboxUploader.DeleteFileOverPeer }.json.decodeToString()
        )
        assertEquals(author, delete.owner)
        assertEquals(replyGtid, delete.file.globalTransitId)
    }

    // What the send gives our local row once it's there.
    private suspend fun stampGlobalTransitId(commentId: Uuid, globalTransitId: Uuid) {
        val identityId = env.credentialsManager.requireActiveCredentials().getIdentityId()
        val local = env.databaseManager.driveMainIndex.selectHomebaseFileByUnique(identityId, channelDrive, commentId)!!
        val stamped = local.fileMetadata.copy(globalTransitId = globalTransitId, updated = local.fileMetadata.updated.addMilliseconds(1))
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = identityId,
            driveId = channelDrive,
            fileHeaders = listOf(local.copy(fileMetadata = stamped)),
            cursor = null,
        )
    }

    private suspend fun drainOutbox(): List<Outbox> =
        buildList { while (true) add(env.databaseManager.outbox.checkout() ?: break) }

    private suspend fun readRequest(driveId: Uuid, uniqueId: Uuid): UploadFileRequest {
        val row: Outbox = env.outboxRow(driveId, uniqueId) ?: error("no outbox row for $uniqueId")
        return OdinSystemSerializer.deserialize(row.json.decodeToString())
    }
}
