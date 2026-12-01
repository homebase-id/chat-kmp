package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostCommentContent
import id.homebase.core.feed.services.PeerCommentsDiskCache
import id.homebase.core.feed.services.PostCommentsService
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

class PostCommentsIncrementalTest {

    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias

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

    private fun keyHeader() = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16)))

    private fun TestScope.service(
        driveQueryProvider: DriveQueryProvider = env.driveQueryProvider,
        timeSource: TimeSource = TimeSource.Monotonic,
        diskCache: PeerCommentsDiskCache = env.peerCommentsDisk,
    ) =
        PostCommentsService(
            databaseManager = env.databaseManager,
            credentialsManager = env.credentialsManager,
            eventBus = env.eventBus,
            outboxSync = env.outboxSync,
            uploadService = env.uploadService,
            optimisticWriter = env.optimisticWriter,
            fileOps = env.fileOps,
            driveQueryProvider = driveQueryProvider,
            // Unconfined so the EventBus collector subscribes eagerly; a StandardTestDispatcher
            // would leave it unsubscribed until the next dispatch and drop the test's batch.
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            userPreferences = env.userPreferences,
            diskCache = diskCache,
            timeSource = timeSource,
        )

    private fun post(
        id: Uuid,
        senderOdinId: OdinId? = null,
        globalTransitId: Uuid? = null,
        channelId: String = channelDrive.toString(),
    ) = FeedPostItem(
        id = id,
        fileId = Uuid.random(),
        globalTransitId = globalTransitId,
        driveId = if (senderOdinId != null) SystemDriveConstants.feedDrive.alias else channelDrive,
        keyHeader = keyHeader(),
        payloads = emptyList(),
        caption = "",
        type = PostType.Tweet,
        channelId = channelId,
        slug = "",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = senderOdinId,
        originalAuthor = senderOdinId,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )

    private fun commentFile(uniqueId: Uuid, groupId: Uuid, body: String, userDateMs: Long) =
        HomebaseFile(
            fileId = Uuid.random(),
            driveId = channelDrive,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = keyHeader(),
            fileMetadata = FileMetadata(
                created = UnixTimeUtc(userDateMs),
                updated = UnixTimeUtc(userDateMs),
                appData = AppFileMetaData(
                    uniqueId = uniqueId,
                    groupId = groupId,
                    fileType = FeedProtocol.CommentFileType,
                    userDate = userDateMs,
                    content = OdinSystemSerializer.serialize(
                        PostCommentContent(version = FeedProtocol.CommentVersion, body = body)
                    ),
                ),
            ),
            serverMetadata = ServerMetadata(),
        )

    private suspend fun seedLocalComment(commentId: Uuid, groupId: Uuid, body: String) {
        env.optimisticWriter.writeNewFile(
            driveId = channelDrive,
            keyHeader = keyHeader(),
            unecryptedMetadata = UploadFileMetadata(
                allowDistribution = false,
                isEncrypted = false,
                appData = UploadAppFileMetaData(
                    uniqueId = commentId,
                    groupId = groupId,
                    fileType = FeedProtocol.CommentFileType,
                    userDate = 500,
                    content = OdinSystemSerializer.serialize(
                        PostCommentContent(version = FeedProtocol.CommentVersion, body = body)
                    ),
                ),
            ),
            originalRecipientCount = 0,
            fileSystemType = FileSystemType.Standard,
        )
    }

    @Test
    fun replyArrivingBeforeItsParent_isBufferedThenSurfacesWhenTheParentLands() = runFeedTest {
        val postId = Uuid.random()
        val parentCommentId = Uuid.random()
        val replyId = Uuid.random()

        val comments = service().commentsFor(post(postId))
        advanceUntilIdle()
        assertEquals(emptyList(), comments.value)

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = channelDrive,
                batchData = listOf(commentFile(replyId, parentCommentId, "a reply", 2_000)),
            )
        )
        advanceUntilIdle()
        assertEquals(
            emptyList(), comments.value,
            "a reply whose parent hasn't been seen must be buffered, not shown under nothing",
        )

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = channelDrive,
                batchData = listOf(commentFile(parentCommentId, postId, "the parent", 1_000)),
            )
        )
        advanceUntilIdle()

        assertEquals(listOf(parentCommentId, replyId), comments.value!!.map { it.id })
        assertEquals(parentCommentId, comments.value!!.last().replyToId)
    }

    @Test
    fun commentOnAnUnobservedPost_isNotRoutedIntoAnotherPostsThread() = runFeedTest {
        val postId = Uuid.random()
        val comments = service().commentsFor(post(postId))
        advanceUntilIdle()

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = channelDrive,
                batchData = listOf(commentFile(Uuid.random(), Uuid.random(), "elsewhere", 1_000)),
            )
        )
        advanceUntilIdle()

        assertEquals(emptyList(), comments.value)
    }

    // The Ktor engine runs on its own dispatcher, which the virtual scheduler can't drain:
    // advanceUntilIdle() returns before the request is even issued.
    private suspend fun <T> awaitOffTestClock(block: suspend () -> T): T =
        withContext(Dispatchers.Default) { withTimeout(10_000) { block() } }

    private fun peerProvider(respond: suspend (call: Int) -> String): DriveQueryProvider {
        var calls = 0
        return DriveQueryProvider(
            httpClient = HttpClient(MockEngine { respond(respond(++calls), HttpStatusCode.OK) }),
            credentialsManager = env.credentialsManager,
        )
    }

    private fun followedPost(author: OdinId, gtid: Uuid, encrypted: Boolean = false) = post(
        id = gtid,
        senderOdinId = author,
        globalTransitId = gtid,
        channelId = FeedProtocol.PublicChannelDriveAlias.toString(),
    ).let { val now = Clock.System.now().toEpochMilliseconds(); it.copy(isEncrypted = encrypted, createdMs = now, userDateMs = now) }

    @Test
    fun followedPost_loadsTheAuthorsCommentsOverPeer() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val peerDrive = FeedProtocol.PublicChannelDriveAlias
        // A feed-drive reference has no uniqueId, so its id IS its globalTransitId.
        val gtid = Uuid.random()
        val peerCommentId = Uuid.random()

        var calls = 0
        val provider = DriveQueryProvider(
            httpClient = HttpClient(
                MockEngine {
                    calls++
                    val body = if (calls == 1) {
                        peerBatchJson(author, peerDrive, peerCommentId, gtid, "peer comment")
                    } else {
                        emptyPeerBatchJson()
                    }
                    respond(body, HttpStatusCode.OK)
                }
            ),
            credentialsManager = env.credentialsManager,
        )

        val comments = service(provider).commentsFor(
            post(
                id = gtid,
                senderOdinId = author,
                globalTransitId = gtid,
                channelId = peerDrive.toString(),
            )
        )
        advanceUntilIdle()

        val loaded = awaitOffTestClock { comments.filterNotNull().first { it.isNotEmpty() } }
        assertEquals(listOf(peerCommentId), loaded.map { it.id })
        assertEquals("peer comment", loaded.single().body)
    }

    @Test
    fun followedPost_afterTheTtl_servesTheCachedThreadThenRefreshesKeepingLocalComments() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val peerDrive = FeedProtocol.PublicChannelDriveAlias
        val gtid = Uuid.random()
        val localCommentId = Uuid.random()
        val firstPeerId = Uuid.random()
        val secondPeerId = Uuid.random()
        seedLocalComment(localCommentId, groupId = gtid, body = "my own comment")
        advanceUntilIdle()

        var calls = 0
        val releaseRefresh = CompletableDeferred<Unit>()
        val provider = DriveQueryProvider(
            httpClient = HttpClient(
                MockEngine {
                    calls++
                    val body = when (calls) {
                        1 -> peerBatchJson(author, peerDrive, firstPeerId, gtid, "first")
                        3 -> {
                            releaseRefresh.await()
                            peerBatchJson(author, peerDrive, secondPeerId, gtid, "second")
                        }
                        else -> emptyPeerBatchJson()
                    }
                    respond(body, HttpStatusCode.OK)
                }
            ),
            credentialsManager = env.credentialsManager,
        )
        val clock = TestTimeSource()
        val service = service(provider, clock)
        val post = post(id = gtid, senderOdinId = author, globalTransitId = gtid, channelId = peerDrive.toString())

        val comments = service.commentsFor(post)
        advanceUntilIdle()
        awaitOffTestClock { comments.filterNotNull().first { list -> list.any { it.id == firstPeerId } } }

        clock += 1.minutes
        service.commentsFor(post)
        advanceUntilIdle()
        assertEquals(2, calls, "within the TTL the cached thread is served without a query")

        clock += 2.minutes
        val stale = service.commentsFor(post)
        assertEquals(
            setOf(localCommentId, firstPeerId), stale.value!!.map { it.id }.toSet(),
            "a stale thread stays on screen while it refreshes",
        )
        releaseRefresh.complete(Unit)
        advanceUntilIdle()

        val refreshed = awaitOffTestClock {
            stale.filterNotNull().first { list -> list.any { it.id == secondPeerId } }
        }
        assertEquals(setOf(localCommentId, secondPeerId), refreshed.map { it.id }.toSet())
    }

    @Test
    fun followedPost_anOwnComment_keepsOurTextAndTheAuthorsRouting() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val ownId = Uuid.random()
        seedLocalComment(ownId, groupId = gtid, body = "local copy")
        advanceUntilIdle()
        val provider = peerProvider { call ->
            if (call == 1) {
                peerBatchJson(author, FeedProtocol.PublicChannelDriveAlias, ownId, gtid, "author's copy")
            } else {
                emptyPeerBatchJson()
            }
        }

        val comments = service(provider).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        // Media and reactions go to the author's copy.
        val loaded = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.driveOwnerOdinId == author } }
        }
        assertEquals(listOf("local copy"), loaded.map { it.body }, "an edit acts on our own file")

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = channelDrive,
                batchData = listOf(commentFile(ownId, gtid, "edited", 4_000)),
            )
        )
        advanceUntilIdle()

        assertEquals(listOf("edited"), comments.value!!.map { it.body })
    }

    @Test
    fun followedPost_aCommentDeletedHere_staysGoneWhenARefetchStillCarriesIt() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val peerDrive = FeedProtocol.PublicChannelDriveAlias
        val gtid = Uuid.random()
        val ownId = Uuid.random()
        val laterId = Uuid.random()
        val provider = peerProvider { call ->
            when (call) {
                1 -> peerBatchJson(author, peerDrive, ownId, gtid, "mine")
                3 -> peerBatchJson(
                    author, peerDrive,
                    listOf(PeerComment(ownId, gtid, "mine"), PeerComment(laterId, gtid, "later")),
                )
                else -> emptyPeerBatchJson()
            }
        }
        val clock = TestTimeSource()
        val service = service(provider, clock)
        val post = followedPost(author, gtid)

        val comments = service.commentsFor(post)
        advanceUntilIdle()
        awaitOffTestClock { comments.filterNotNull().first { list -> list.any { it.id == ownId } } }

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = channelDrive,
                batchData = listOf(commentFile(ownId, gtid, "mine", 3_000).copy(fileState = FileState.Deleted)),
            )
        )
        advanceUntilIdle()
        assertEquals(emptyList(), comments.value)

        clock += 3.minutes
        service.commentsFor(post)
        advanceUntilIdle()
        val refreshed = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.id == laterId } }
        }

        assertEquals(listOf(laterId), refreshed.map { it.id })
    }

    @Test
    fun followedPost_aCommentDeletedHereBeforeTheThreadLoads_isNotRevivedByTheAuthorsCopy() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val peerDrive = FeedProtocol.PublicChannelDriveAlias
        val gtid = Uuid.random()
        val ownId = Uuid.random()
        val otherId = Uuid.random()
        seedLocalComment(ownId, groupId = gtid, body = "mine")
        env.optimisticWriter.deleteFile(channelDrive, ownId, recipients = null)
        advanceUntilIdle()
        val provider = peerProvider { call ->
            if (call == 1) {
                peerBatchJson(
                    author, peerDrive,
                    listOf(PeerComment(ownId, gtid, "mine"), PeerComment(otherId, gtid, "theirs")),
                )
            } else {
                emptyPeerBatchJson()
            }
        }

        val comments = service(provider).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val loaded = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.id == otherId } }
        }

        assertEquals(listOf(otherId), loaded.map { it.id })
    }

    @Test
    fun followedPost_ownReplyToTheAuthorsComment_isFoundAndStaysNested() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val peerCommentId = Uuid.random()
        val ownReplyId = Uuid.random()
        seedLocalComment(ownReplyId, groupId = peerCommentId, body = "my reply")
        advanceUntilIdle()
        val provider = peerProvider { call ->
            if (call == 1) {
                // An older app version's reply: the author's server files it under the post, not under its parent comment.
                peerBatchJson(
                    author, FeedProtocol.PublicChannelDriveAlias,
                    listOf(PeerComment(peerCommentId, gtid, "theirs"), PeerComment(ownReplyId, gtid, "my reply")),
                )
            } else {
                emptyPeerBatchJson()
            }
        }

        val comments = service(provider).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val loaded = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.driveOwnerOdinId == author && it.id == ownReplyId } }
        }

        assertEquals(listOf(ownReplyId, peerCommentId), loaded.map { it.id })
        assertEquals(peerCommentId, loaded.first().replyToId)
    }

    @Test
    fun followedPost_aNewServiceShowsTheThreadFromDiskBeforeTheNetworkAnswers() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val peerCommentId = Uuid.random()
        val first = peerProvider { call ->
            if (call == 1) {
                peerBatchJson(author, FeedProtocol.PublicChannelDriveAlias, peerCommentId, gtid, "theirs")
            } else {
                emptyPeerBatchJson()
            }
        }
        val loaded = service(first).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        awaitOffTestClock { loaded.filterNotNull().first { list -> list.any { it.id == peerCommentId } } }

        val network = CompletableDeferred<Unit>()
        val afterRestart = peerProvider {
            network.await()
            emptyPeerBatchJson()
        }
        val comments = service(afterRestart).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val fromDisk = awaitOffTestClock { comments.filterNotNull().first() }
        network.complete(Unit)

        assertEquals(listOf("theirs"), fromDisk.map { it.body })
    }

    @Test
    fun followedPost_fromDisk_anOwnReplyIsAlreadyNested() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val peerCommentId = Uuid.random()
        val ownReplyId = Uuid.random()
        seedLocalComment(ownReplyId, groupId = peerCommentId, body = "my reply")
        advanceUntilIdle()
        val first = peerProvider { call ->
            if (call == 1) {
                peerBatchJson(
                    author, FeedProtocol.PublicChannelDriveAlias,
                    listOf(PeerComment(peerCommentId, gtid, "theirs"), PeerComment(ownReplyId, gtid, "my reply")),
                )
            } else {
                emptyPeerBatchJson()
            }
        }
        val loaded = service(first).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        awaitOffTestClock { loaded.filterNotNull().first { list -> list.any { it.id == peerCommentId } } }

        val network = CompletableDeferred<Unit>()
        val afterRestart = peerProvider {
            network.await()
            emptyPeerBatchJson()
        }
        val comments = service(afterRestart).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val fromDisk = awaitOffTestClock { comments.filterNotNull().first() }
        network.complete(Unit)

        assertEquals(peerCommentId, fromDisk.single { it.id == ownReplyId }.replyToId)
    }

    // The web references the parent comment's globalTransitId, which the host's Comment writer makes the groupId.
    private fun webThread(gtid: Uuid, parentId: Uuid, replyId: Uuid): List<PeerComment> {
        val parent = PeerComment(parentId, groupId = gtid, body = "theirs")
        return listOf(parent, PeerComment(replyId, groupId = parent.globalTransitId, body = "a web reply"))
    }

    @Test
    fun followedPost_aReplyWrittenOnTheWeb_isNestedUnderItsParent() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val parentId = Uuid.random()
        val replyId = Uuid.random()
        val host = peerCommentHost(env.credentialsManager, author, webThread(gtid, parentId, replyId))

        val comments = service(host).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val loaded = awaitOffTestClock { comments.filterNotNull().first() }

        assertEquals(setOf(parentId, replyId), loaded.map { it.id }.toSet())
        assertEquals(parentId, loaded.single { it.id == replyId }.replyToId)
    }

    @Test
    fun followedPost_ourReplyFiledUnderItsParentsGlobalTransitId_isFetchedAndShownOnce() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val parentId = Uuid.random()
        val parentGtid = Uuid.random()
        val ownReplyId = Uuid.random()
        seedLocalComment(ownReplyId, groupId = parentId, body = "my reply")
        advanceUntilIdle()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(
                PeerComment(parentId, groupId = gtid, body = "theirs", globalTransitId = parentGtid),
                PeerComment(ownReplyId, groupId = parentGtid, body = "my reply"),
            ),
        )

        val comments = service(host).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val loaded = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.driveOwnerOdinId == author && it.id == ownReplyId } }
        }

        assertEquals(listOf(ownReplyId, parentId), loaded.map { it.id })
        assertEquals(parentId, loaded.first().replyToId)
    }

    @Test
    fun followedPost_aWebReplyToAnOlderAppReply_isNestedUnderTheRootComment() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val parentId = Uuid.random()
        val ownReply = PeerComment(Uuid.random(), groupId = gtid, body = "my reply")
        val webReplyId = Uuid.random()
        seedLocalComment(ownReply.uniqueId, groupId = parentId, body = "my reply")
        advanceUntilIdle()
        val host = peerCommentHost(
            env.credentialsManager, author,
            listOf(
                PeerComment(parentId, groupId = gtid, body = "theirs"),
                ownReply,
                PeerComment(webReplyId, groupId = ownReply.globalTransitId, body = "a web reply"),
            ),
        )

        val comments = service(host).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val loaded = awaitOffTestClock {
            comments.filterNotNull().first { list -> list.any { it.id == webReplyId } }
        }

        assertEquals(parentId, loaded.single { it.id == webReplyId }.replyToId)
    }

    @Test
    fun followedPost_fromDisk_aReplyWrittenOnTheWebIsNested() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val parentId = Uuid.random()
        val replyId = Uuid.random()
        val host = peerCommentHost(env.credentialsManager, author, webThread(gtid, parentId, replyId))
        val loaded = service(host).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        awaitOffTestClock { loaded.filterNotNull().first() }

        val network = CompletableDeferred<Unit>()
        val afterRestart = peerProvider {
            network.await()
            emptyPeerBatchJson()
        }
        val comments = service(afterRestart).commentsFor(followedPost(author, gtid))
        advanceUntilIdle()
        val fromDisk = awaitOffTestClock { comments.filterNotNull().first() }
        network.complete(Unit)

        assertEquals(parentId, fromDisk.single { it.id == replyId }.replyToId)
    }

    @Test
    fun followedPost_anEncryptedPostsThreadIsNotWrittenToDisk() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val peerCommentId = Uuid.random()
        val provider = peerProvider { call ->
            if (call == 1) {
                peerBatchJson(author, FeedProtocol.PublicChannelDriveAlias, peerCommentId, gtid, "secret")
            } else {
                emptyPeerBatchJson()
            }
        }

        val comments = service(provider).commentsFor(followedPost(author, gtid, encrypted = true))
        advanceUntilIdle()
        awaitOffTestClock { comments.filterNotNull().first { list -> list.any { it.id == peerCommentId } } }

        assertNull(env.peerCommentsDisk.read(gtid))
    }

    @Test
    fun followedPost_whenThePeerQueryFails_degradesToTheLocalComments() = runFeedTest {
        val author = OdinId("frodo.homebase.id")
        val gtid = Uuid.random()
        val localCommentId = Uuid.random()
        seedLocalComment(localCommentId, groupId = gtid, body = "my own comment")
        advanceUntilIdle()

        val peerQueried = CompletableDeferred<Unit>()
        val provider = DriveQueryProvider(
            httpClient = HttpClient(
                MockEngine {
                    peerQueried.complete(Unit)
                    respondError(HttpStatusCode.InternalServerError)
                }
            ),
            credentialsManager = env.credentialsManager,
        )

        val comments = service(provider).commentsFor(
            post(
                id = gtid,
                senderOdinId = author,
                globalTransitId = gtid,
                channelId = FeedProtocol.PublicChannelDriveAlias.toString(),
            )
        )
        advanceUntilIdle()
        awaitOffTestClock { peerQueried.await() }

        assertEquals(
            listOf(localCommentId), comments.value!!.map { it.id },
            "a failing peer read must not throw away the locally-known comments",
        )
    }
}
