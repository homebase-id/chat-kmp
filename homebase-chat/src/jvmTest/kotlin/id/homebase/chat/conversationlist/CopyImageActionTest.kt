package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.services.ChatMessageActionServiceTestFixture
import id.homebase.chat.widget.canCopyImage
import id.homebase.resources.MR
import id.homebase.resources.chat_error_copy_image
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class CopyImageActionTest {

    private fun payload(key: String, contentType: String, uploaded: Boolean = true) = PayloadDescriptor(
        key = key,
        contentType = contentType,
        iv = if (uploaded) Base64Bytes(ByteArray(16)) else null,
    )

    private fun viewer(vararg payloads: PayloadDescriptor) = FullScreenOverlay.ViewMessageData(
        messageId = Uuid.random(),
        title = "Alice",
        userDate = Instant.fromEpochMilliseconds(0),
        content = "",
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        payloads = payloads.toList(),
        keyHeader = KeyHeader.empty(),
        selectedPayloadKey = payloads.first().key,
    )

    @Test
    fun theViewerOffersCopyFromItsOwnPayloadsOnlyForAnUploadedImage() {
        assertTrue(viewer(payload("chat_img0", "image/jpeg")).canCopyImage())
        assertTrue(viewer(payload("chat_vid0", "video/mp4"), payload("chat_img1", "image/png")).canCopyImage())
        assertFalse(viewer(payload("chat_vid0", "video/mp4")).canCopyImage())
        assertFalse(viewer(payload("chat_img0", "image/jpeg", uploaded = false)).canCopyImage())
    }

    @Test
    fun aCopyForAMessageThatIsNeitherLoadedNorInTheViewerShowsTheCopyError() = runTest {
        val events = mutableListOf<ConversationListUiEvent>()
        ChatMessageActionServiceTestFixture().use { fixture ->
            val handler = mediaDownloadHandler(this, fixture, MutableStateFlow(MessageListUiState()), sendEvent = { events += it })
            handler.handleCopyImage(ConversationListUiAction.CopyImage(Uuid.random(), "chat_img0"))
            runCurrent()
        }
        assertEquals(listOf<ConversationListUiEvent>(ConversationListUiEvent.ShowErrorMessage(MR.string.chat_error_copy_image)), events)
    }

    @Test
    fun aCopyOfANonImagePayloadInTheViewerShowsTheCopyError() = runTest {
        val events = mutableListOf<ConversationListUiEvent>()
        val overlay = viewer(payload("chat_vid0", "video/mp4"))
        ChatMessageActionServiceTestFixture().use { fixture ->
            val handler = mediaDownloadHandler(this, fixture, MutableStateFlow(MessageListUiState(fullScreenOverlay = overlay)), sendEvent = { events += it })
            handler.handleCopyImage(ConversationListUiAction.CopyImage(overlay.messageId, "chat_vid0"))
            runCurrent()
        }
        assertEquals(listOf<ConversationListUiEvent>(ConversationListUiEvent.ShowErrorMessage(MR.string.chat_error_copy_image)), events)
    }
}
