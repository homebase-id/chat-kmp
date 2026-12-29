package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.widget.preview.previewFiles
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class DocumentViewerActionsTest {

    private val actions = mutableListOf<ConversationListUiAction>()

    private fun message(uploaded: Boolean = true) = MessageUiModel(
        id = Uuid.random(), globalTransitId = null, fileId = Uuid.random(), conversationId = Uuid.random(), content = "",
        userDate = Instant.fromEpochMilliseconds(0), modified = null, created = Instant.fromEpochMilliseconds(0),
        originalAuthor = OdinId("sam.example.com"), sender = OdinId("sam.example.com"), displayName = "Sam",
        messageAppData = MessageAppData(), reactionPreview = null, previewThumbnail = null,
        payloads = List(3) {
            PayloadDescriptor(key = "chat_web$it", contentType = "text/plain", iv = if (uploaded) Base64Bytes(ByteArray(16)) else null)
        }.toPersistentList(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        versionTag = Uuid.random(), isPendingSend = !uploaded, hasMore = false,
    )

    private fun ComposeUiTest.show(message: MessageUiModel, failed: Set<String> = emptySet(), sharing: Set<String> = emptySet(), loaded: Boolean = true) {
        val overlay = FullScreenOverlay.FilePreviewData(message.id, message.fileId, message.payloads.previewFiles(), "chat_web0", message.userDate, failed)
        val state = MessageListUiState(
            messages = if (loaded) persistentListOf(MessageListContentModel.Message(message)) else persistentListOf(),
            fullScreenOverlay = overlay, sharingFiles = sharing,
        )
        setContent {
            HomebaseTheme {
                SharedTransitionLayout {
                    AnimatedVisibility(visible = true) {
                        ChatMediaViewer(overlay, state, vaultActive = false, { actions += it }, this@SharedTransitionLayout, this)
                    }
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
    }

    private fun ComposeUiTest.count(label: String) = onAllNodesWithContentDescription(label).fetchSemanticsNodes().size

    @Test
    fun shareSendsTheDocumentOnScreenAndForwardItsMessage() = runComposeUiTest {
        mainClock.autoAdvance = false
        val message = message()
        show(message)
        repeat(2) {
            onRoot().performTouchInput { swipeLeft() }
            mainClock.advanceTimeBy(2_000)
        }
        onNodeWithContentDescription("Share").performClick()
        assertEquals(listOf("chat_web2"), actions.filterIsInstance<ConversationListUiAction.ShareMedia>().map { it.payloadKey })

        actions.clear()
        onNodeWithContentDescription("Forward").performClick()
        assertEquals(listOf(ConversationListUiAction.CloseFullScreenOverlay, ConversationListUiAction.ForwardMessage(message)), actions.toList())
    }

    @Test
    fun aDocumentBeingSharedShowsItAndCannotBeSharedAgain() = runComposeUiTest {
        mainClock.autoAdvance = false
        val message = message()
        show(message, sharing = setOf("${message.id}_chat_web0"))
        assertEquals(0, count("Share"))
        onNodeWithContentDescription("Sharing…").performClick()
        assertEquals(0, actions.count { it is ConversationListUiAction.ShareMedia })
    }

    @Test
    fun oneNotUploadedYetIsNotShared() = runComposeUiTest {
        mainClock.autoAdvance = false
        show(message(uploaded = false))
        assertEquals(0, count("Share"))
    }

    @Test
    fun oneThatFailedToLoadIsNotSharedButItsNeighbourIs() = runComposeUiTest {
        mainClock.autoAdvance = false
        show(message(), failed = setOf("chat_web0"))
        assertEquals(0, count("Share"))
        onRoot().performTouchInput { swipeLeft() }
        mainClock.advanceTimeBy(2_000)
        assertEquals(1, count("Share"))
    }

    @Test
    fun aDeletedOrUnloadedMessageOffersNeither() = runComposeUiTest {
        mainClock.autoAdvance = false
        show(message(), loaded = false)
        assertEquals(0, count("Share"))
        assertEquals(0, count("Forward"))
    }
}
