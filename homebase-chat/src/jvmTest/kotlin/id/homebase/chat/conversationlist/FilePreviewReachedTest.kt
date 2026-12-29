package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageActionServiceTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.viewonce.ViewOnceFakeServer
import id.homebase.chat.widget.blankPdf
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.PreviewFile
import id.homebase.chat.widget.preview.previewFiles
import io.ktor.http.HttpStatusCode
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class FilePreviewReachedTest {

    private fun payload(key: String, type: String) = PayloadDescriptor(key = key, contentType = type, iv = Base64Bytes(ByteArray(16) { 5 }))

    private fun message(vararg payloads: PayloadDescriptor) = MessageUiModel(
        id = Uuid.random(), globalTransitId = null, fileId = Uuid.random(), conversationId = Uuid.random(), content = "",
        userDate = Instant.fromEpochMilliseconds(0), modified = null, created = Instant.fromEpochMilliseconds(0),
        originalAuthor = OdinId("sam.example.com"), sender = OdinId("sam.example.com"), displayName = "Sam",
        messageAppData = MessageAppData(), reactionPreview = null, previewThumbnail = null, payloads = payloads.toList().toPersistentList(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 9 })),
        versionTag = Uuid.random(), isPendingSend = false, hasMore = false,
    )

    /** The message's viewer, as a tap on [opened] opens it, with [status] for every fetch. */
    private fun viewing(
        message: MessageUiModel,
        opened: String,
        status: HttpStatusCode,
        server: ViewOnceFakeServer = ViewOnceFakeServer(),
        sendEvent: (ConversationListUiEvent) -> Unit = {},
        block: suspend (MediaDownloadHandler, MutableStateFlow<MessageListUiState>, ViewOnceFakeServer) -> Unit,
    ) = runTest {
        val messages = MutableStateFlow(MessageListUiState(messages = persistentListOf(MessageListContentModel.Message(message))))
        server.start().status = status
        ChatMessageActionServiceTestFixture().use { fixture ->
            val handler = mediaDownloadHandler(this, fixture, messages, server, sendEvent = sendEvent)
            handler.handleMediaClicked(ConversationListUiAction.MediaClicked(message, opened))
            messages.until { it.fullScreenOverlay != null }
            block(handler, messages, server)
        }
    }

    private suspend fun MutableStateFlow<MessageListUiState>.until(met: (MessageListUiState) -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { first(met) } }

    private val MessageListUiState.preview get() = fullScreenOverlay as? FullScreenOverlay.FilePreviewData

    @Test
    fun `the preview pages the documents of a message in its order`() {
        val payloads = listOf(
            payload(ChatProtocol.DefaultPayloadKey, "application/json"),
            payload(ChatProtocol.PAYLOAD_KEY_LINKS, "application/json"),
            payload("chat_web0", "application/pdf"),
            payload("chat_web1", "image/jpeg"),
            payload("chat_web2", "text/markdown").copy(descriptorContent = "notes.md"),
            payload("chat_web3", "application/zip"),
            payload("chat_web4", "video/mp4"),
            payload("chat_web5", "text/plain"),
        )
        assertEquals(
            listOf(
                PreviewFile("chat_web0", "chat_web0", FilePreviewKind.Pdf),
                PreviewFile("chat_web2", "notes.md", FilePreviewKind.Markdown),
                PreviewFile("chat_web5", "chat_web5", FilePreviewKind.Text),
            ),
            payloads.previewFiles(),
        )
    }

    @Test
    fun `a file is fetched when it is reached and not before`() {
        val message = message(payload("chat_web0", "text/plain"), payload("chat_web1", "text/plain"))
        viewing(message, "chat_web0", HttpStatusCode.OK) { handler, messages, server ->
            assertEquals("chat_web0", assertNotNull(messages.value.preview).payloadKey)
            assertEquals(0, server.requests)

            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web1"))
            messages.until { it.decryptedFiles.isNotEmpty() }
            assertEquals(setOf(DecryptedFileKey(message.fileId, "chat_web1")), messages.value.decryptedFiles.keys)
        }
    }

    @Test
    fun `an opened PDF that was sent without a first page gets one from the copy`() {
        val message = message(payload("chat_web0", "application/pdf"), payload("chat_web1", "application/pdf"))
        viewing(message, "chat_web0", HttpStatusCode.OK, ViewOnceFakeServer(plainImage = blankPdf(1).encodeToByteArray())) { handler, messages, server ->
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web1"))
            val page = DecryptedFileKey(message.fileId, "chat_web1", firstPage = true)
            messages.until { page in it.decryptedFiles }
            val image = ImageIO.read(File(messages.value.decryptedFiles.getValue(page)))
            assertEquals(4f / 3f, image.height.toFloat() / image.width, 0.01f)

            File(messages.value.decryptedFiles.getValue(page.copy(firstPage = false))).delete()
            server.status = HttpStatusCode.NotFound
            // The handler lets go of the file just after it draws the page.
            withContext(Dispatchers.Default) { delay(200) }
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web1"))
            messages.until { page !in it.decryptedFiles }
        }
    }

    @Test
    fun `one of several files that fails keeps the viewer open and is fetched again when reached again`() {
        val message = message(payload("chat_web0", "text/plain"), payload("chat_web1", "text/plain"))
        viewing(message, "chat_web0", HttpStatusCode.NotFound) { handler, messages, server ->
            val reached = ConversationListUiAction.FilePreviewReached(message.id, "chat_web1")
            handler.handleFilePreviewReached(reached)
            messages.until { it.preview?.failedKeys == setOf("chat_web1") }

            server.status = HttpStatusCode.OK
            // The handler lets go of the file just after it reports the failure.
            withContext(Dispatchers.Default) { delay(200) }
            handler.handleFilePreviewReached(reached)
            messages.until { it.decryptedFiles.isNotEmpty() }
            assertEquals(emptySet(), messages.value.preview?.failedKeys)
        }
    }

    @Test
    fun `a lone file that fails closes the viewer`() {
        val message = message(payload("chat_web0", "text/plain"), payload("chat_web1", "image/jpeg"))
        viewing(message, "chat_web0", HttpStatusCode.NotFound) { handler, messages, _ ->
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web0"))
            messages.until { it.fullScreenOverlay == null }
            assertNull(messages.value.fullScreenOverlay)
        }
    }

    @Test
    fun `a message sent while its viewer is open is read under the server's file id`() {
        val pending = message(payload("chat_web0", "text/plain"), payload("chat_web1", "text/plain"))
        viewing(pending, "chat_web0", HttpStatusCode.OK) { handler, messages, _ ->
            val sent = pending.copy(fileId = Uuid.random())
            // Its first fetch, under the old id, is still running when it is reached again.
            handler.handleDecryptFile(ConversationListUiAction.DecryptFile(pending.id, "chat_web1"))
            messages.update { it.copy(messages = persistentListOf(MessageListContentModel.Message(sent))) }
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(pending.id, "chat_web1"))
            messages.until { DecryptedFileKey(sent.fileId, "chat_web1") in it.decryptedFiles }
            val open = assertNotNull(messages.value.preview)
            assertEquals(sent.fileId, open.fileId)
            assertEquals("chat_web1", open.reachedKey)
        }
    }

    @Test
    fun `sharing hands over the copy already opened, under the document's own name, once`() {
        val message = message(
            payload("chat_web0", "application/pdf").copy(descriptorContent = "cover.pdf"),
            payload("chat_web1", "application/pdf").copy(descriptorContent = "invoice.pdf"),
        )
        val content = blankPdf(1)
        val events = Channel<ConversationListUiEvent>(Channel.UNLIMITED)
        viewing(message, "chat_web0", HttpStatusCode.OK, ViewOnceFakeServer(plainImage = content.encodeToByteArray()), { events.trySend(it) }) { handler, messages, server ->
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web1"))
            messages.until { it.decryptedFiles.isNotEmpty() }
            val fetched = server.requests

            val share = ConversationListUiAction.ShareMedia(message.id, "chat_web1")
            handler.handleShareMedia(share)
            assertEquals(setOf("${message.id}_chat_web1"), messages.value.sharingFiles)
            handler.handleShareMedia(share)
            messages.until { it.sharingFiles.isEmpty() }

            val shared = File(assertIs<ConversationListUiEvent.ShareFile>(events.tryReceive().getOrNull()).filePath)
            assertEquals("invoice.pdf", shared.name)
            assertEquals(content, shared.readText())
            assertNull(events.tryReceive().getOrNull(), "a second tap started a second share")
            assertEquals(fetched, server.requests)
        }
    }

    @Test
    fun `a share that fails says so and can be started again`() {
        val message = message(payload("chat_web0", "application/pdf").copy(iv = null))
        val events = Channel<ConversationListUiEvent>(Channel.UNLIMITED)
        viewing(message, "chat_web0", HttpStatusCode.OK, sendEvent = { events.trySend(it) }) { handler, messages, _ ->
            handler.handleShareMedia(ConversationListUiAction.ShareMedia(message.id, "chat_web0"))
            messages.until { it.sharingFiles.isEmpty() }
            assertIs<ConversationListUiEvent.ShowErrorMessage>(events.tryReceive().getOrNull())
        }
    }

    @Test
    fun `a file whose message is gone fails instead of loading for ever`() {
        val message = message(payload("chat_web0", "text/plain"), payload("chat_web1", "text/plain"))
        viewing(message, "chat_web0", HttpStatusCode.OK) { handler, messages, _ ->
            messages.update { it.copy(messages = persistentListOf()) }
            handler.handleFilePreviewReached(ConversationListUiAction.FilePreviewReached(message.id, "chat_web1"))
            messages.until { it.preview?.failedKeys == setOf("chat_web1") }
        }
    }
}
