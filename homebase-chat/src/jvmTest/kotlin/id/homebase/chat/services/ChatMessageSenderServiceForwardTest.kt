package id.homebase.chat.services

import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.CreateFileResult
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.crypto.AesCbc
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.SegmentedVideo
import id.homebase.api.video.VideoCompressor
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.api.video.VideoProber
import id.homebase.api.video.VideoProgressListener
import id.homebase.api.video.VideoQuality
import id.homebase.api.video.hls.HlsSegments
import id.homebase.api.video.hls.readHls
import id.homebase.api.video.videoAccess
import id.homebase.api.video.videoMetadataFrom
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.testPayloadReader
import id.homebase.upload.ContentHashes
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.BatchResult
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.upload.EMPTY_BUNDLE
import id.homebase.upload.PayloadBundle
import id.homebase.upload.PayloadBundleEncryptionService
import id.homebase.upload.PayloadBundleEncryptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive

/**
 * A contact card is the first typed kind with `allowForward = true`, and a typed kind stores its
 * descriptor VERBATIM in `appData.content`. `MessageAppData` has a default for every field and the
 * serializer ignores unknown keys, so re-wrapping the descriptor in that envelope succeeds silently
 * and lands a card with no `displayName` — which fails `ContactCardDescriptor`'s required-field
 * decode and paints the receiver's unsupported-format chip instead of the card.
 */
class ChatMessageSenderServiceForwardTest {

    private class DbBackedLookup : MessageLookup {
        var fileLookup: suspend (Uuid) -> HomebaseFile? = { null }

        override suspend fun getMessage(messageId: Uuid): MessageUiModel? = null

        override suspend fun getMessageFile(messageId: Uuid): HomebaseFile? = fileLookup(messageId)

        override suspend fun getMessages(
            messageIds: List<Uuid>,
            conversationId: Uuid,
        ): BatchResult<MessageUiModel> =
            BatchResult(records = emptyList(), hasMoreRows = false, cursor = QueryBatchCursor())

        override suspend fun loadFullMessage(conversationId: Uuid, messageId: Uuid): String? = null

        override fun findCachedFileId(messageId: Uuid): Uuid? = null
    }

    private suspend fun ChatMessageSenderServiceTestFixture.headerContentOf(uniqueId: Uuid): String? =
        dbm.driveMainIndex
            .selectHomebaseFileByUnique(testIdentityId, chatDriveId, uniqueId)
            ?.fileMetadata?.appData?.content

    @Test
    fun `forwarding a contact card carries the descriptor itself, not a MessageAppData envelope`() = runTest {
        val lookup = DbBackedLookup()

        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(messageLookup = { _: DatabaseManager -> lookup })
            lookup.fileLookup = { uid ->
                fixture.dbm.driveMainIndex
                    .selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, uid)
            }

            val source = fixture.seedConversation(others = listOf("bob.test"))
            val target = fixture.seedConversation(others = listOf("carol.test"))
            val messageId = Uuid.random()
            val descriptor = ContactCardDescriptor(
                displayName = "Ada Vance",
                phones = listOf("+14155550123"),
                emails = listOf("ada@example.com"),
            )

            service.sendNewTypedMessage(
                messageUniqueId = messageId,
                conversationId = source,
                content = MessageContent.ContactCard(descriptor),
                previousMessageUniqueId = null,
            )

            val forwarded = service.forwardMessage(messageId, listOf(target))

            val storedContent = fixture.headerContentOf(forwarded.single().uniqueId)
            assertNotNull(storedContent, "the forwarded card must have header content")

            val reparsed = MessageContentParser.parse(
                ChatProtocol.ChatContactCardMessageDataType,
                storedContent,
            )
            assertEquals(
                descriptor,
                (reparsed as? MessageContent.ContactCard)?.descriptor,
                "a forwarded contact card must re-parse to the card that was forwarded",
            )
        }
    }

    /**
     * The other side of the branch: a text message's content IS a MessageAppData, and forwarding it
     * has to rebuild that envelope rather than copy it — a forward does not carry the quote of the
     * message it came from.
     */
    @Test
    fun `forwarding a text reply still rebuilds the envelope, dropping the quote`() =
        runTest {
            val lookup = DbBackedLookup()

            ChatMessageSenderServiceTestFixture().use { fixture ->
                val service = fixture.build(messageLookup = { _: DatabaseManager -> lookup })
                lookup.fileLookup = { uid ->
                    fixture.dbm.driveMainIndex
                        .selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, uid)
                }

                val source = fixture.seedConversation(others = listOf("bob.test"))
                val target = fixture.seedConversation(others = listOf("carol.test"))
                val messageId = Uuid.random()

                service.replyToMessage(
                    messageUniqueId = messageId,
                    conversationId = source,
                    replyTo = ReplyPreview(
                        replyUniqueId = Uuid.random(),
                        authorOdinId = "bob.test",
                        message = "what is her number?",
                    ),
                    messageText = "here is the number",
                    previousMessageUniqueId = null,
                    payloadBundle = null,
                )

                val forwarded = service.forwardMessage(messageId, listOf(target))

                val storedContent = fixture.headerContentOf(forwarded.single().uniqueId)
                assertNotNull(storedContent, "the forwarded text must have header content")

                val envelope = OdinSystemSerializer.deserialize<MessageAppData>(storedContent)
                assertEquals("here is the number", envelope.getMessage())
                assertNull(envelope.replyPreview, "a forward is not a reply to the original's parent")
            }
        }

    @Test
    fun `forwarding a shared moment sends an ordinary message with its description as the text`() = runTest {
        val lookup = DbBackedLookup()

        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(messageLookup = { _: DatabaseManager -> lookup })
            lookup.fileLookup = { uid ->
                fixture.dbm.driveMainIndex
                    .selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, uid)
            }
            val source = fixture.seedConversation(others = listOf("bob.test"))
            val target = fixture.seedConversation(others = listOf("carol.test"))
            val messageId = Uuid.random()
            val hash = Uuid.random()
            service.sendNewTypedMessage(
                messageUniqueId = messageId,
                conversationId = source,
                content = MessageContent.Moment(MomentDescriptor.shared("Temple at dawn", mapOf("chat_web0" to hash))),
                previousMessageUniqueId = null,
            )

            val forwardedId = service.forwardMessage(messageId, listOf(target)).single().uniqueId

            val appData = fixture.dbm.driveMainIndex
                .selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, forwardedId)
                ?.fileMetadata?.appData
            assertEquals(0, appData?.dataType ?: 0)
            val envelope = OdinSystemSerializer.deserialize<MessageAppData>(assertNotNull(appData?.content))
            assertEquals("Temple at dawn", envelope.getMessage())
            assertEquals(mapOf("chat_web0" to hash), envelope.sourceHashes)
        }
    }

    @Test
    fun `forwarding a view-once message throws and enqueues nothing`() = runTest {
        val lookup = DbBackedLookup()

        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(messageLookup = { _: DatabaseManager -> lookup })
            lookup.fileLookup = { uid ->
                fixture.dbm.driveMainIndex
                    .selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, uid)
            }

            val source = fixture.seedConversation(others = listOf("bob.test"))
            val target = fixture.seedConversation(others = listOf("carol.test"))
            val messageId = Uuid.random()

            service.sendNewTypedMessage(
                messageUniqueId = messageId,
                conversationId = source,
                content = MessageContent.ViewOnce(
                    id.homebase.chat.viewonce.ViewOnceDescriptor(id.homebase.chat.viewonce.ViewOnceDescriptor.KIND_IMAGE)
                ),
                previousMessageUniqueId = null,
            )
            val rowsBefore = fixture.outboxRowCount()

            val failure = runCatching { service.forwardMessage(messageId, listOf(target)) }.exceptionOrNull()

            assertIs<IllegalArgumentException>(failure)
            assertEquals(rowsBefore, fixture.outboxRowCount(), "nothing may be enqueued for the target")
        }
    }

    private class RecordingEncryptor : PayloadBundleEncryptor {
        override suspend fun stageBundle(uniqueId: Uuid, bundle: PayloadBundle?, scope: CoroutineScope) = bundle ?: EMPTY_BUNDLE
        override suspend fun discard(bundle: PayloadBundle) = Unit

        val seen = mutableListOf<Map<String, ByteArray>>()
        val paths = mutableListOf<String>()
        override suspend fun encryptBundle(
            uniqueId: Uuid,
            bundle: PayloadBundle?,
            aesKey: SecureByteArray,
            scope: CoroutineScope,
            hashes: ContentHashes?,
        ): PayloadBundle {
            seen += bundle?.payloads.orEmpty().associate { it.key to File(it.filePath).readBytes() }
            paths += bundle?.payloads.orEmpty().map { it.filePath }
            return PayloadBundle(payloads = emptyList(), thumbnails = emptyList(), previewThumbs = emptyList())
        }
    }

    private class SealingRecorder(fileOps: FileOperationsProvider) : PayloadBundleEncryptor {
        private val real = PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps), EventBus())
        val sent = mutableListOf<Pair<SecureByteArray, Map<String, Pair<ByteArray, ByteArray>>>>()

        override suspend fun stageBundle(uniqueId: Uuid, bundle: PayloadBundle?, scope: CoroutineScope) = real.stageBundle(uniqueId, bundle, scope)
        override suspend fun discard(bundle: PayloadBundle) = real.discard(bundle)
        override suspend fun encryptBundle(
            uniqueId: Uuid,
            bundle: PayloadBundle?,
            aesKey: SecureByteArray,
            scope: CoroutineScope,
            hashes: ContentHashes?,
        ): PayloadBundle = real.encryptBundle(uniqueId, bundle, aesKey, scope, hashes).also { out ->
            sent += aesKey to out.payloads.associate { it.key to (assertNotNull(it.iv) to File(it.filePath).readBytes()) }
        }
    }

    private class HlsForward(val plain: List<ByteArray>, val playlist: String, val sent: Pair<SecureByteArray, Map<String, Pair<ByteArray, ByteArray>>>, val paths: List<String>)

    private suspend fun forwardHls(sourceDrive: Uuid? = null): HlsForward {
        val sourceKey = KeyHeader.newRandom16()
        val iv = ByteArray(16) { (it * 3).toByte() }
        val plain = listOf(5000, 3000, 4000).map { ByteArray(it).also(Random::nextBytes) }
        val cipher = plain.map { AesCbc.encrypt(it, sourceKey.aesKey, iv) }
        val stored = cipher.reduce(ByteArray::plus)
        val playlist = playlistOf(iv, cipher)
        val fileOps = DiskFileOperationsProvider()
        val recorder = SealingRecorder(fileOps)
        val paths = mutableListOf<String>()
        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { request ->
            paths += request.url.encodedPath
            respond(stored, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
        }
        fileOps.use { forward(fileOps, recorder, handler) { chatDrive ->
            HomebaseFile(
                fileId = Uuid.random(),
                driveId = sourceDrive ?: chatDrive,
                fileState = FileState.Active,
                fileSystemType = FileSystemType.Standard,
                keyHeader = sourceKey,
                fileMetadata = FileMetadata(
                    appData = AppFileMetaData(content = OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive(""))), dataType = 0, groupId = Uuid.random()),
                    payloads = listOf(PayloadDescriptor(key = "chat_web0", contentType = "video/mp2t", iv = Base64Bytes(iv))),
                ),
                serverMetadata = ServerMetadata(),
            )
        } }
        return HlsForward(plain, playlist, recorder.sent.single(), paths)
    }

    // A player reads an HLS video by its playlist's byte ranges, each decrypted on its own under the playlist's IV.
    private suspend fun HlsForward.assertEachSegmentDecrypts() {
        val (key, payloads) = sent
        val (sentIv, sentBytes) = payloads.getValue("chat_web0")
        HlsSegments(playlist).all.forEachIndexed { n, segment ->
            assertContentEquals(segment.iv, sentIv, "the payload keeps the IV its playlist names")
            assertContentEquals(plain[n], AesCbc.decrypt(sentBytes.copyOfRange(segment.offset.toInt(), segment.end.toInt()), key, segment.iv), "segment $n")
        }
    }

    @Test
    fun `a forwarded HLS video still decrypts segment by segment under its playlist`() = runTest {
        forwardHls().assertEachSegmentDecrypts()
    }

    @Test
    fun `a file on another app's drive forwards the same way, read from its own drive`() = runTest {
        val vault = Uuid.random()
        val forward = forwardHls(sourceDrive = vault)
        forward.assertEachSegmentDecrypts()
        assertTrue(forward.paths.isNotEmpty() && forward.paths.all { "/drives/$vault/" in it }, forward.paths.toString())
    }

    private class MediaForwardFixture(val sizeBytes: Int) {
        val sourceKey = KeyHeader.newRandom16()
        val iv = ByteArray(16) { (it + 1).toByte() }
        val plaintext = ByteArray(sizeBytes).also { Random.nextBytes(it) }
        val fileOps = DiskFileOperationsProvider()
        val encryptor = RecordingEncryptor()
        var payloadGets = 0
        var thumbGets = 0
        private var cachedBody: ByteArray? = null
        suspend fun body(): ByteArray =
            cachedBody ?: KeyHeader(iv = iv, aesKey = sourceKey.aesKey).encryptDataAes(plaintext).also { cachedBody = it }

        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { request ->
            if (request.url.encodedPath.contains("thumb")) {
                thumbGets++
                respond(ByteArray(8) { 7 }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/webp"))
            } else {
                payloadGets++
                respond(body(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
            }
        }

        fun sourceFile(chatDriveId: Uuid, withThumb: Boolean, content: String): HomebaseFile = HomebaseFile(
            fileId = Uuid.random(),
            driveId = chatDriveId,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = sourceKey,
            fileMetadata = FileMetadata(
                appData = AppFileMetaData(content = content, dataType = 0, groupId = Uuid.random()),
                payloads = listOf(
                    PayloadDescriptor(
                        key = "chat_web0",
                        contentType = "video/mp4",
                        iv = Base64Bytes(iv),
                        thumbnails = if (withThumb) listOf(
                            ThumbnailDescriptor(pixelWidth = 10, pixelHeight = 10, contentType = "image/webp")
                        ) else null,
                    )
                ),
            ),
            serverMetadata = ServerMetadata(),
        )
    }

    private suspend fun forward(
        fileOps: DiskFileOperationsProvider,
        encryptor: PayloadBundleEncryptor,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        targets: List<List<String>> = listOf(listOf("carol.test")),
        extraTargets: List<Uuid> = emptyList(),
        queued: suspend (List<UploadFileRequest>) -> Unit = {},
        source: (chatDriveId: Uuid) -> HomebaseFile,
    ) {
        val lookup = DbBackedLookup()
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(
                messageLookup = { _: DatabaseManager -> lookup },
                encryptorOverride = encryptor,
                engineHandler = handler,
                fileOps = fileOps,
            )
            val file = source(fixture.chatDriveId)
            lookup.fileLookup = { file }
            val targetIds = targets.map { fixture.seedConversation(others = it) } + extraTargets

            val forwarded = service.forwardMessage(Uuid.random(), targetIds)

            assertEquals(targets.size, forwarded.size)
            assertEquals(targets.size.toLong(), fixture.outboxRowCount())
            queued(fixture.drainOutbox().map { OdinSystemSerializer.deserialize<UploadFileRequest>(it.json.decodeToString()) })
        }
    }

    private suspend fun forwardMedia(
        media: MediaForwardFixture,
        targets: List<List<String>>,
        withThumb: Boolean = false,
        queued: suspend (List<UploadFileRequest>) -> Unit = {},
    ) {
        val content = OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive("clip")))
        media.fileOps.use {
            forward(media.fileOps, media.encryptor, media.handler, targets, queued = queued) { chatDrive -> media.sourceFile(chatDrive, withThumb, content) }
        }
    }

    // The payloads are the source's bytes under its key; each file's own header gets its own IV.
    @Test
    fun `every target of a forward keeps the source's key under a fresh header IV`() = runTest {
        val media = MediaForwardFixture(20_000)
        var keys = emptyList<KeyHeader>()

        forwardMedia(media, listOf(listOf("carol.test"), listOf("dave.test"))) { requests -> keys = requests.map { it.keyHeader } }

        assertEquals(2, keys.size)
        keys.forEach { assertContentEquals(media.sourceKey.aesKey.unsafeBytes, it.aesKey.unsafeBytes) }
        val ivs = keys.map { it.iv.toList() } + listOf(media.sourceKey.iv.toList())
        assertEquals(ivs.size, ivs.toSet().size, "each file's header has its own IV")
    }

    // Only stored payloads need the source's key; a source with none may not even have one (an unencrypted file's is empty).
    @Test
    fun `a forward with no stored payloads gets a key of its own`() = runTest {
        val media = MediaForwardFixture(0)
        var keys = emptyList<KeyHeader>()
        val content = OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive("just text")))

        media.fileOps.use {
            forward(media.fileOps, media.encryptor, media.handler, queued = { requests -> keys = requests.map { it.keyHeader } }) { chatDrive ->
                media.sourceFile(chatDrive, withThumb = false, content).let { it.copy(fileMetadata = it.fileMetadata.copy(payloads = null)) }
            }
        }

        assertFalse(keys.single().aesKey.unsafeBytes.contentEquals(media.sourceKey.aesKey.unsafeBytes))
    }

    @Test
    fun `a moment carried over from the Moments app goes to each chat as stored, quietly, under its given ids`() = runTest {
        val media = MediaForwardFixture(20_000)
        val momentsDrive = Uuid.random()
        val content = OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive("")))
        val ids = listOf(Uuid.random(), Uuid.random())
        var requests = emptyList<UploadFileRequest>()
        var contents = emptyList<String?>()

        media.fileOps.use {
            ChatMessageSenderServiceTestFixture().use { fixture ->
                val service = fixture.build(encryptorOverride = media.encryptor, engineHandler = media.handler, fileOps = media.fileOps)
                val chats = listOf(fixture.seedConversation(others = listOf("carol.test")), fixture.seedConversation(others = listOf("dave.test")))

                service.carryOverMoment(media.sourceFile(momentsDrive, withThumb = false, content), "Kyoto", ids.zip(chats), UnixTimeUtc(1_000))

                requests = fixture.drainOutbox().map { OdinSystemSerializer.deserialize<UploadFileRequest>(it.json.decodeToString()) }
                contents = ids.map { fixture.headerContentOf(it) }
            }
        }

        assertEquals(ids.toSet(), requests.map { it.metadata.appData.uniqueId }.toSet())
        requests.forEach { request ->
            assertContentEquals(media.sourceKey.aesKey.unsafeBytes, request.keyHeader.aesKey.unsafeBytes)
            assertTrue(request.existingFileIsSuccess, "another device's carry of the same moment counts as sent")
            assertEquals(false, request.transitOptions?.useAppNotification)
            assertEquals(1_000L, request.metadata.appData.userDate)
            assertEquals(ChatProtocol.ChatMomentMessageDataType, request.metadata.appData.dataType)
        }
        contents.forEach { content ->
            val moment = assertIs<MessageContent.Moment>(MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, assertNotNull(content)))
            assertEquals("Kyoto", moment.descriptor?.description)
            assertTrue(moment.descriptor?.isShared == true)
        }
        media.encryptor.seen.forEach { assertTrue(media.body().contentEquals(it.getValue("chat_web0")), "every chat gets the payload as stored") }
    }

    @Test
    fun `a forward that fails part-way leaves no stored copy behind`() = runTest {
        val media = MediaForwardFixture(20_000)
        val staging = File(media.fileOps.getOutboxStagingDirectory())
        val content = OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive("clip")))

        media.fileOps.use {
            val failure = runCatching {
                // The second target doesn't exist, so its send throws after the first was queued with a copy.
                forward(media.fileOps, media.encryptor, media.handler, listOf(listOf("carol.test")), extraTargets = listOf(Uuid.random())) {
                    media.sourceFile(it, withThumb = false, content)
                }
            }.exceptionOrNull()

            assertNotNull(failure)
            val queued = media.encryptor.paths.map { File(it).name }
            assertEquals(1, queued.size, "the first target was queued with its copy")
            assertEquals(queued, staging.listFiles().orEmpty().map { it.name }.filter { it.startsWith("fwd_") }, "only the queued copy is left")
        }
    }

    @Test
    fun `forwarding a payload over the render limit streams it instead of reading it whole`() = runTest {
        val media = MediaForwardFixture(PayloadSizePolicy.RENDER_LIMIT_BYTES.toInt() + 1)

        forwardMedia(media, listOf(listOf("carol.test")))

        assertEquals(1, media.encryptor.seen.size)
        assertTrue(media.body().contentEquals(media.encryptor.seen.single().getValue("chat_web0")), "the payload goes on as stored")
    }

    @Test
    fun `a large forward to a group and a 1-1 hands every target the full file`() = runTest {
        val media = MediaForwardFixture(PayloadSizePolicy.RENDER_LIMIT_BYTES.toInt() + 1)

        forwardMedia(media, listOf(listOf("carol.test"), listOf("dave.test", "erin.test")))

        assertEquals(2, media.encryptor.seen.size)
        media.encryptor.seen.forEach { assertTrue(media.body().contentEquals(it.getValue("chat_web0")), "every target sends it as stored") }
        assertEquals(1, media.payloadGets, "the payload is downloaded once and shared by the targets")
        assertEquals(2, media.encryptor.paths.toSet().size, "each target's row owns its file: the outbox deletes it once sent")
    }

    @Test
    fun `a small payload is streamed to disk too and never held as a byte array`() = runTest {
        val media = MediaForwardFixture(20_000)

        forwardMedia(media, listOf(listOf("carol.test")), withThumb = true)

        assertTrue(media.body().contentEquals(media.encryptor.seen.single().getValue("chat_web0")), "the payload goes on as stored")
        assertEquals(emptyList(), media.fileOps.inMemoryWrites.filter { it.contains("fwd_") })
        assertEquals(1, media.thumbGets, "the thumbnail still travels with the forward")
    }

    // Keeps what an upload POSTs and serves it back as the server does: whole, or by a player's byte range.
    private class FakeDriveServer {
        private val stored = mutableMapOf<Uuid, Map<String, ByteArray>>()
        var rangedReads = 0

        fun payload(file: HomebaseFile, key: String): ByteArray = stored.getValue(file.fileId).getValue(key)

        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { request ->
            val path = request.url.encodedPath
            if (request.method == HttpMethod.Post) {
                val fileId = Uuid.random()
                stored[fileId] = payloadParts(request.body.toByteArray(), assertNotNull(request.body.contentType?.parameter("boundary")))
                val created = CreateFileResult(fileId, Uuid.parse(path.substringAfter("/drives/").substringBefore('/')), newVersionTag = Uuid.random())
                respond(OdinSystemSerializer.serialize(created), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                val (fileId, key, start, length) = assertNotNull(PAYLOAD_PATH.find(path), path).destructured
                val bytes = stored.getValue(Uuid.parse(fileId)).getValue(key)
                val served = if (start.isEmpty()) bytes else bytes.copyOfRange(start.toInt(), start.toInt() + length.toInt()).also { rangedReads++ }
                respond(served, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("application/octet-stream"), "payloadencrypted" to listOf("true")))
            }
        }

        private fun payloadParts(body: ByteArray, boundary: String): Map<String, ByteArray> {
            val parts = mutableMapOf<String, ByteArray>()
            val delimiter = "\r\n--$boundary".encodeToByteArray()
            var at = body.indexOf("--$boundary".encodeToByteArray(), 0)
            while (true) {
                val next = body.indexOf(delimiter, at + 1).takeIf { it >= 0 } ?: break
                val headersEnd = body.indexOf("\r\n\r\n".encodeToByteArray(), at)
                PAYLOAD_PART.find(body.copyOfRange(at, headersEnd).decodeToString())?.let { parts[it.groupValues[1]] = body.copyOfRange(headersEnd + 4, next) }
                at = next + 2
            }
            return parts
        }

        private fun ByteArray.indexOf(needle: ByteArray, from: Int): Int =
            (from..size - needle.size).firstOrNull { start -> needle.indices.all { this[start + it] == needle[it] } } ?: -1

        private companion object {
            val PAYLOAD_PATH = Regex("""/files/([0-9a-f-]{36})/payload/([^/]+)(?:/(\d+)/(\d+))?$""")
            val PAYLOAD_PART = Regex("""name="payload"; filename="([^"]+)"""")
        }
    }

    // Stands in for the platform segmenter (HlsSegmenter, or ffmpeg on desktop): cuts the video where told and encrypts
    // each segment on its own under the key header the processor hands it, as both do.
    private class SyntheticSegmenter(private val segments: List<ByteArray>, private val cacheDir: String) : VideoCompressor, VideoProber {
        override suspend fun compress(
            inputPath: String,
            onProgress: VideoProgressListener?,
            trimStartMs: Long?,
            trimEndMs: Long?,
            quality: VideoQuality,
            keepMetadata: Boolean,
            sourceVideoBitrateBps: Int?,
        ): String = File(cacheDir, "compressed_${Uuid.random()}.mp4").also { File(inputPath).copyTo(it) }.path

        override suspend fun segmentAndEncrypt(inputPath: String, keyHeader: KeyHeader?, onProgress: VideoProgressListener?): SegmentedVideo {
            val key = assertNotNull(keyHeader, "a chat video is encrypted")
            assertContentEquals(segments.reduce(ByteArray::plus), File(inputPath).readBytes())
            val dir = File(AppCacheDirs.scratchPath(cacheDir, AppCacheDirs.HLS), "${AppCacheDirs.HLS_DIR_PREFIX}${Uuid.random()}").apply { mkdirs() }
            val cipher = segments.map { key.encryptDataAes(it) }
            val ts = File(dir, "index.ts").apply { writeBytes(cipher.reduce(ByteArray::plus)) }
            val playlist = File(dir, "index.m3u8").apply { writeText(playlistOf(key.iv, cipher)) }
            return SegmentedVideo(playlistPath = playlist.path, segmentsPath = ts.path)
        }

        override suspend fun getDurationMs(inputPath: String) = 24_000L
        override suspend fun getFfmpegVersion(): String? = null
        override fun canRead(contentType: String) = true
    }

    @Test
    fun `an HLS video sent, forwarded and downloaded decrypts to the original, segment by segment and whole`() = runTest {
        // Over HLS_MIN_BYTES in all, so the send segments it; no segment a whole number of AES blocks.
        val segments = listOf(1_900_001, 1_700_013, 1_650_007, 333).map { ByteArray(it).also(Random::nextBytes) }
        val original = segments.reduce(ByteArray::plus)
        val server = FakeDriveServer()
        val lookup = DbBackedLookup()

        DiskFileOperationsProvider().use { fileOps ->
            DiskFileOperationsProvider().use { receiver ->
                ChatMessageSenderServiceTestFixture().use { fixture ->
                    val segmenter = SyntheticSegmenter(segments, fileOps.getCacheDirectory())
                    val service = fixture.build(
                        encryptorOverride = PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps, segmenter, segmenter), EventBus()),
                        messageLookup = { _: DatabaseManager -> lookup },
                        engineHandler = server.handler,
                        fileOps = fileOps,
                    )
                    val http = HttpClient(MockEngine { server.handler(this, it) })
                    val credentials = fixture.credentialsManager
                    val uploader = DriveUploadProvider(http, credentials, fileOps)
                    // The outbox's upload of the message's row; the file as the server then holds it.
                    suspend fun uploadQueued(uniqueId: Uuid): HomebaseFile {
                        val row = fixture.drainOutboxInDependencyOrder().single()
                        val created = assertNotNull(uploader.uploadFile(OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())))
                        val local = fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, uniqueId)
                        return assertNotNull(local).copy(fileId = created.fileId)
                    }

                    val clip = File(fileOps.getCacheDirectory(), "clip.mp4").apply { writeBytes(original) }.path
                    val messageId = Uuid.random()
                    service.sendNewMessage(
                        messageUniqueId = messageId,
                        conversationId = fixture.seedConversation(others = listOf("bob.test")),
                        messageText = "",
                        previousMessageUniqueId = null,
                        payloadBundle = MessageAttachmentBuilder.buildSingle(AttachmentInput(clip, "video/mp4"), fileOps, "chat_web0"),
                    )
                    val source = uploadQueued(messageId)
                    lookup.fileLookup = { source }

                    val target = fixture.seedConversation(others = listOf("carol.test"))
                    val forwarded = uploadQueued(service.forwardMessage(messageId, listOf(target)).single().uniqueId)

                    assertContentEquals(server.payload(source, "chat_web0"), server.payload(forwarded, "chat_web0"), "the forward uploads the stored bytes as they are")
                    assertContentEquals(source.keyHeader.aesKey.unsafeBytes, forwarded.keyHeader.aesKey.unsafeBytes)
                    assertFalse(source.keyHeader.iv.contentEquals(forwarded.keyHeader.iv), "the forward's header has an IV of its own")

                    // Read back on another device, as its player and its save read a received video.
                    val cache = DriveFileProviderCached(http, credentials, receiver)
                    val reader = testPayloadReader(http, credentials, cache, receiver, DriveFileProvider(http, credentials, cache))
                    val at = PayloadLocation.Own(forwarded.driveId, forwarded.fileId)
                    val video = forwarded.fileMetadata.payloads.orEmpty().single { it.key == "chat_web0" }
                    val keyHeader = KeyHeader(assertNotNull(video.iv).bytes, forwarded.keyHeader.aesKey)
                    val playlist = videoMetadataFrom(assertNotNull(video.descriptorContent), video.key, video.contentType) {
                        reader.bytes(at, it, keyHeader)?.bytes?.decodeToString()
                    }?.hlsPlaylist
                    val hls = HlsSegments(assertNotNull(playlist, "the forward carries the playlist"))
                    assertEquals(segments.size, hls.all.size)

                    hls.all.forEachIndexed { n, segment ->
                        val played = reader.videoAccess(at).readHls(hls, at.driveId, at.fileId, video.key, keyHeader, segment.offset, segment.length)
                        assertContentEquals(segments[n], played, "segment $n as the player reads it")
                    }
                    assertEquals(segments.size, server.rangedReads, "the player reads each segment by its byte range")

                    val saved = ByteArrayOutputStream()
                    assertTrue(reader.stream(at, video.key, keyHeader, cache = false, segments = hls) { flow -> flow.collect { saved.write(it) } })
                    assertContentEquals(original, saved.toByteArray(), "the whole video as a save decrypts it")
                }
            }
        }
    }
}

private fun playlistOf(iv: ByteArray, cipher: List<ByteArray>): String {
    var offset = 0L
    return buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\",IV=0x${iv.toHexString()}")
        cipher.forEach {
            appendLine("#EXTINF:6.0,")
            appendLine("#EXT-X-BYTERANGE:${it.size}@$offset")
            appendLine("index.ts")
            offset += it.size
        }
    }
}
