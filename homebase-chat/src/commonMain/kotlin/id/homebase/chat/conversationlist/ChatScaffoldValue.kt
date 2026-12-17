@file:OptIn(ExperimentalMaterial3AdaptiveApi::class)

package id.homebase.chat.conversationlist

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldDefaults
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldDestinationItem
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldValue
import androidx.compose.material3.adaptive.layout.calculateThreePaneScaffoldValue
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import kotlin.uuid.Uuid

internal sealed interface ChatDetail {
    data class Open(val conversation: EnrichedConversationUiModel) : ChatDetail

    /** Selected, but the list hasn't produced it yet — a notification tap outruns the stream. */
    data class Loading(val id: Uuid) : ChatDetail

    data object None : ChatDetail
}

internal fun chatDetail(
    selectedConversationId: Uuid?,
    activeConversations: List<EnrichedConversationUiModel>,
): ChatDetail {
    if (selectedConversationId == null) return ChatDetail.None
    val open = activeConversations.find { it.conversation.id == selectedConversationId }
    return if (open == null) ChatDetail.Loading(selectedConversationId) else ChatDetail.Open(open)
}

// The conversation or its media viewer owns the window: compact shows only the detail pane, and a
// two-pane window lifts the viewer and the attachment editor over both panes.
fun chatOwnsWindow(
    uiState: ConversationListUiState,
    messagesUiState: MessageListUiState,
    isExpanded: Boolean,
): Boolean = isChatListCaptureOpen(messagesUiState) || if (isExpanded) {
    messagesUiState.hoistedMediaViewer(isExpandedLayout = true) != null ||
        messagesUiState.hoistedAttachmentEditor(isExpandedLayout = true) != null
} else {
    chatDetail(uiState.selectedConversationId, uiState.activeConversations) is ChatDetail.Open
}

/** A conversation, open or still loading, has its pane beside the list; a phone shows only an open one, which [chatOwnsWindow] covers. */
fun chatShowsConversationPane(uiState: ConversationListUiState, isExpanded: Boolean): Boolean =
    isExpanded && uiState.selectedConversationId != null

private fun isChatListCaptureOpen(messagesUiState: MessageListUiState): Boolean =
    (messagesUiState.fullScreenOverlay as? FullScreenOverlay.AttachmentData)?.isChatListCapture == true

// The view-once viewer is black to the screen's edge, so the app scaffold must not pad it for the home indicator.
fun showsViewOnceViewer(messagesUiState: MessageListUiState): Boolean =
    messagesUiState.fullScreenOverlay is FullScreenOverlay.ViewOnceViewer

private val adaptStrategies = ListDetailPaneScaffoldDefaults.adaptStrategies()

internal fun chatScaffoldValue(isExpanded: Boolean, detail: ChatDetail): ThreePaneScaffoldValue =
    calculateThreePaneScaffoldValue(
        maxHorizontalPartitions = if (isExpanded) 2 else 1,
        adaptStrategies = adaptStrategies,
        // One destination is enough for a two-pane window: the library expands the destination's
        // own pane, then walks Primary/Secondary/Tertiary to fill whatever partition is left over.
        currentDestination = ThreePaneScaffoldDestinationItem<Nothing>(
            pane = if (detail is ChatDetail.Open) {
                ListDetailPaneScaffoldRole.Detail
            } else {
                ListDetailPaneScaffoldRole.List
            },
        ),
    )
