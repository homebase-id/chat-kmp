package id.homebase.core.feed

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.core.feed.services.postAcl
import id.homebase.core.feed.services.PostAudience
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.api.client.link.LinkPreview
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.LinkPreviewDescriptor
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostSenderService
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostContent
import id.homebase.core.feed.services.PrimaryMediaFile
import id.homebase.core.feed.services.PostType
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FeedPostSenderServiceTest {

    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias

    private lateinit var env: FeedTestEnv

    private fun sender() = FeedPostSenderService(
        outboxSync = env.outboxSync,
        uploadService = env.uploadService,
        optimisticWriter = env.optimisticWriter,
        fileOps = env.fileOps,
        userPreferences = env.userPreferences,
        scope = env.scope,
    )

    private suspend fun readRequest(postId: Uuid): UploadFileRequest {
        val row = env.outboxRow(channelDrive, postId)
        assertNotNull(row, "createPost must enqueue an upload for the post")
        assertEquals(DriveOutboxUploader.UploadNewFile, row.uploadType)
        return OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())
    }

    private suspend fun seedPost(postId: Uuid) {
        val content = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = postId.toString(),
                channelId = channelDrive.toString(),
                type = PostType.Tweet,
                caption = "delete me",
                slug = "post-to-delete",
            )
        )
        env.optimisticWriter.writeNewFile(
            driveId = channelDrive,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            unecryptedMetadata = UploadFileMetadata(
                allowDistribution = true,
                isEncrypted = false,
                appData = UploadAppFileMetaData(
                    uniqueId = postId,
                    fileType = FeedProtocol.PostFileType,
                    content = content,
                ),
            ),
            originalRecipientCount = 0,
            fileSystemType = FileSystemType.Standard,
        )
    }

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

    @Test
    fun createPost_publicText_enqueuesUnencryptedAnonymousTweet() = runFeedTest {
        val result = sender().createPost(
            channelId = channelDrive,
            caption = "hello feed",
            attachments = emptyList(),
            acl = postAcl(PostAudience.Public),
        )
        advanceUntilIdle()

        val request = readRequest(result.uniqueId)
        assertEquals(FeedProtocol.PostFileType, request.metadata.appData.fileType)
        assertEquals(FeedProtocol.TweetDataType, request.metadata.appData.dataType)
        assertEquals(result.uniqueId, request.metadata.appData.uniqueId)
        assertFalse(request.metadata.isEncrypted, "a public post must ship unencrypted")
        assertEquals(SecurityGroupType.Anonymous.value, request.metadata.accessControlList?.requiredSecurityGroup)
        val content = OdinSystemSerializer.deserialize<PostContent>(request.metadata.appData.content!!)
        assertEquals("hello feed", content.caption)
        assertEquals(PostType.Tweet, content.type)
        assertEquals(channelDrive.toString(), content.channelId)
        assertEquals(null, content.primaryMediaFile)
    }

    @Test
    fun createPost_withAnImage_namesItsFirstPayloadAsThePrimaryMediaFile() {
        val dir = kotlin.io.path.createTempDirectory("feed-primary-media").toFile()
        val photo = java.io.File(dir, "photo.jpg").apply { writeBytes(jpeg()) }
        val fileOps = JvmFileOperationsProvider()
        runTest {
            env = FeedTestEnv(this, fileOps = fileOps)
            env.login()
            advanceUntilIdle()
            try {
                val result = sender().createPost(
                    channelId = channelDrive,
                    caption = "a photo",
                    attachments = listOf(AttachmentInput(photo.path, "image/jpeg")),
                    acl = postAcl(PostAudience.Public),
                )
                advanceUntilIdle()

                val request = readRequest(result.uniqueId)
                val first = request.payloads.first { it.key == FeedProtocol.mediaPayloadKey(0) }
                val content = OdinSystemSerializer.deserialize<PostContent>(request.metadata.appData.content!!)
                assertEquals(PostType.Media, content.type)
                assertEquals(
                    PrimaryMediaFile(fileKey = FeedProtocol.mediaPayloadKey(0), type = first.contentType),
                    content.primaryMediaFile,
                )
                assertTrue(first.contentType.startsWith("image/"))
                assertTrue(""""primaryMediaFile":{"fileKey":"${FeedProtocol.mediaPayloadKey(0)}"""" in request.metadata.appData.content!!)
            } finally {
                env.close()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun createPost_withALinkPreview_writesTheLinksPayloadAsThePrimaryMediaFile() = runTest {
        env = FeedTestEnv(this, fileOps = JvmFileOperationsProvider())
        env.login()
        advanceUntilIdle()
        try {
            val result = sender().createPost(
                channelId = channelDrive,
                caption = "read https://example.com",
                attachments = emptyList(),
                acl = postAcl(PostAudience.Public),
                linkPreview = LinkPreview(title = "Example", url = "https://example.com", imageUrl = null, imageHeight = null, imageWidth = null),
            )
            advanceUntilIdle()

            val request = readRequest(result.uniqueId)
            val link = request.payloads.single { it.key == FeedProtocol.LinksPayloadKey }
            val content = OdinSystemSerializer.deserialize<PostContent>(request.metadata.appData.content!!)
            assertEquals(PrimaryMediaFile(fileKey = FeedProtocol.LinksPayloadKey, type = link.contentType), content.primaryMediaFile)
            assertEquals(PostType.Tweet, content.type)
            val descriptor = OdinSystemSerializer.deserialize<List<LinkPreviewDescriptor>>(link.descriptorContent!!).single()
            assertEquals("https://example.com", descriptor.url)
            assertEquals("Example", descriptor.title)
        } finally {
            env.close()
        }
    }

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap().apply { allocN32Pixels(64, 64); erase(0xFF336699.toInt()) }
        return Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.JPEG)!!.bytes
    }

    @Test
    fun createPost_circles_isEncryptedConnectedWithTheCircleIds() = runFeedTest {
        val circleId = Uuid.random().toString()
        val result = sender().createPost(
            channelId = channelDrive,
            caption = "just for the circle",
            attachments = emptyList(),
            acl = postAcl(PostAudience.Circles, listOf(circleId)),
        )
        advanceUntilIdle()

        val request = readRequest(result.uniqueId)
        assertTrue(request.metadata.isEncrypted, "a circles post must be encrypted")
        assertEquals(SecurityGroupType.Connected.value, request.metadata.accessControlList?.requiredSecurityGroup)
        assertEquals(listOf(circleId), request.metadata.accessControlList?.circleIdList)
    }

    @Test
    fun createPost_sameCaptionTwice_getsDistinctPosts() = runFeedTest {
        val acl = postAcl(PostAudience.Public)
        val first = sender().createPost(channelDrive, "same words", emptyList(), acl)
        val second = sender().createPost(channelDrive, "same words", emptyList(), acl)
        assertNotEquals(first.uniqueId, second.uniqueId)
    }

    @Test
    fun createPost_captionOverTheHeaderBudget_spillsToTheTextPayload() = runFeedTest {
        val long = "x".repeat(HomebaseProtocol.MaxHeaderContentBytes + 100)
        val result = sender().createPost(channelDrive, long, emptyList(), postAcl(PostAudience.Public))
        advanceUntilIdle()

        val request = readRequest(result.uniqueId)
        assertTrue(request.payloads.any { it.key == FeedProtocol.FullTextPayloadKey })
        val content = OdinSystemSerializer.deserialize<PostContent>(request.metadata.appData.content!!)
        assertEquals("", content.caption)
    }

    @Test
    fun createPost_repostedArticle_capsItsAbstract() = runFeedTest {
        val embed = EmbeddedPost(type = PostType.Article, caption = "Long read", abstract = "y".repeat(1_000))
        val result = sender().createPost(channelDrive, "", emptyList(), postAcl(PostAudience.Public), embeddedPost = embed)
        advanceUntilIdle()

        val content = OdinSystemSerializer.deserialize<PostContent>(readRequest(result.uniqueId).metadata.appData.content!!)
        assertEquals("y".repeat(FeedProtocol.MaxEmbeddedAbstractCodePoints - 1) + "…", content.embeddedPost?.abstract)
    }

    // An encrypted header grows by a third past the plaintext; the descriptor must fit once encrypted.
    @Test
    fun createPost_encryptedRepostNearTheBudget_stillFitsOnceEncrypted() = runFeedTest {
        val embed = EmbeddedPost(type = PostType.Article, caption = "Long read", abstract = "é".repeat(400))
        val result = sender().createPost(channelDrive, "x".repeat(5_000), emptyList(), postAcl(PostAudience.Owner), embeddedPost = embed)
        advanceUntilIdle()

        val content = readRequest(result.uniqueId).metadata.appData.content!!
        assertTrue(HomebaseProtocol.fitsHeaderContent(content), "descriptor overflows the header once encrypted")
    }

    @Test
    fun createPost_repostOverTheBudget_dropsTheAbstractNotAnEmptyCaption() = runFeedTest {
        val embed = EmbeddedPost(type = PostType.Article, caption = "t".repeat(6_000), abstract = "é".repeat(400))
        val result = sender().createPost(channelDrive, "", emptyList(), postAcl(PostAudience.Public), embeddedPost = embed)
        advanceUntilIdle()

        val request = readRequest(result.uniqueId)
        val content = request.metadata.appData.content!!
        assertTrue(content.encodeToByteArray().size <= HomebaseProtocol.MaxHeaderContentBytes)
        assertEquals(null, OdinSystemSerializer.deserialize<PostContent>(content).embeddedPost?.abstract)
        assertTrue(request.payloads.none { it.key == FeedProtocol.FullTextPayloadKey }, "empty caption must not become a pst_text payload")
    }

    // Only an encrypted header grows past its plaintext; a public one is capped as written.
    @Test
    fun createPost_publicCaptionUnderThePlaintextCap_staysInline() = runFeedTest {
        val result = sender().createPost(channelDrive, "x".repeat(6_000), emptyList(), postAcl(PostAudience.Public))
        advanceUntilIdle()

        val request = readRequest(result.uniqueId)
        assertEquals("x".repeat(6_000), OdinSystemSerializer.deserialize<PostContent>(request.metadata.appData.content!!).caption)
        assertTrue(request.payloads.none { it.key == FeedProtocol.FullTextPayloadKey })
    }

    @Test
    fun createPost_withNothingToPost_isRefused() = runFeedTest {
        assertFailsWith<IllegalArgumentException> {
            sender().createPost(channelDrive, "   ", emptyList(), postAcl(PostAudience.Public))
        }
    }

    @Test
    fun postAcl_circlesNeedAtLeastOneCircle() {
        assertFailsWith<IllegalArgumentException> { postAcl(PostAudience.Circles, emptyList()) }
        assertEquals(
            AccessControlList(requiredSecurityGroup = SecurityGroupType.Anonymous.value),
            postAcl(PostAudience.Public),
        )
    }

    @Test
    fun deletePost_enqueuesDeleteAndCommentCleanupByGroupId() = runFeedTest {
        val postId = Uuid.random()
        seedPost(postId)
        advanceUntilIdle()

        sender().deletePost(channelId = channelDrive, postUniqueId = postId)
        advanceUntilIdle()

        val rows = drainAllRows()
        val groupDelete = rows.firstOrNull { it.uploadType == DriveOutboxUploader.DeleteFilesByGroupId }
        assertNotNull(groupDelete, "deletePost must enqueue a DeleteFilesByGroupId comment cleanup")
        assertTrue(
            groupDelete.json.decodeToString().contains(postId.toString()),
            "the comment-cleanup row must target the post id ($postId) as its groupId",
        )
        assertTrue(
            rows.any { it.uploadType == DriveOutboxUploader.DeleteFile },
            "deletePost must enqueue the post's own DeleteFile",
        )
    }

    private suspend fun drainAllRows(): List<Outbox> {
        val seen = mutableListOf<Outbox>()
        while (true) {
            val row = env.databaseManager.outbox.checkout() ?: break
            seen.add(row)
        }
        return seen
    }
}
