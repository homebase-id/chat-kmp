package id.homebase.chat.services

import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.AesCbc
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.api.video.hls.HlsSegments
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
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.upload.EMPTY_BUNDLE
import id.homebase.upload.PayloadBundle
import id.homebase.upload.PayloadBundleEncryptionService
import id.homebase.upload.PayloadBundleEncryptor
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
        var offset = 0L
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\",IV=0x${iv.toHexString()}")
            cipher.forEach {
                appendLine("#EXTINF:6.0,")
                appendLine("#EXT-X-BYTERANGE:${it.size}@$offset")
                appendLine("index.ts")
                offset += it.size
            }
        }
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
}
