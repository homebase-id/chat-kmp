package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateToContactInfo
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateToConversationSettings
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateToGroupSettings
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateToMessageInfo
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.api.common.OdinId
import id.homebase.api.reporting.ReportingUrlProvider
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.buildConnectToIdentityUrl
import id.homebase.resources.MR
import id.homebase.resources.action_undo
import id.homebase.resources.chat_conversation_archived_confirmation
import id.homebase.resources.chat_conversation_deleted_confirmation
import id.homebase.resources.chat_conversation_restored_confirmation
import id.homebase.resources.chat_conversation_deleting_in_progress
import id.homebase.resources.chat_conversation_leaving_and_deleting_in_progress
import id.homebase.resources.chat_error_accept_rejoin
import id.homebase.resources.chat_error_archive_conversation
import id.homebase.resources.chat_error_clear_conversation
import id.homebase.resources.chat_error_decline_rejoin
import id.homebase.resources.chat_error_delete_conversation
import id.homebase.resources.chat_error_no_ready_recipients
import id.homebase.resources.chat_error_toggle_pin
import id.homebase.resources.chat_error_unarchive_conversation
import id.homebase.resources.chat_group_introduce_everyone_status
import id.homebase.resources.chat_introduce_preflight_in_progress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * Handles conversation-lifecycle action arms (archive / pin / clear / delete /
 * leave-and-delete / rejoin, introduce, connect identities,
 * sheet routing, BlockUser / ReportContent) extracted from
 * `ConversationListViewModel.onAction`.
 *
 * Behavior is byte-identical to the previous in-VM implementation; the move
 * is purely structural — see PR 4b-1 in `lucky-chasing-valley.md` for context.
 */
internal class ConversationLifecycleHandler(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ConversationListUiState>,
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val messageInputTextState: RichTextState,
    private val conversationService: ConversationService,
    private val conversationStream: ConversationStream,
    private val credentialsManager: CredentialsManager,
    private val reportUrlFor: suspend (OdinId) -> String?,
    private val sendEvent: (ConversationListUiEvent) -> Unit,
    private val dispatch: (ConversationListUiAction) -> Unit,
) {

    fun handleTogglePinConversation(action: ConversationListUiAction.TogglePinConversation) {
        scope.launch {
            try {
                val conversation =
                    conversationService.getConversation(action.conversationId)
                        ?: return@launch
                if (conversation.isPinned) {
                    conversationService.unpinConversation(action.conversationId)
                } else {
                    conversationService.pinConversation(action.conversationId)
                }
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") { "toggle pin failed id=${action.conversationId}" }
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_toggle_pin,
                        e,
                    )
                )
            }
        }
    }

    fun handleShowContactInfo(action: ConversationListUiAction.ShowContactInfo) {
        if (action.odinId == uiState.value.ownerSession?.odinId?.domainName) {
            // Show self-conversation settings as owner profile
            sendEvent(
                NavigateToConversationSettings(
                    ChatProtocol.ConversationWithYourselfId.toString()
                )
            )
        } else {
            sendEvent(NavigateToContactInfo(action.odinId))
        }
    }

    fun handleShowMessageInfo(action: ConversationListUiAction.ShowMessageInfo) {
        sendEvent(NavigateToMessageInfo(action.message))
    }

    fun handleDismissSheet() {
        messagesUiState.update { it.copy(uiSheet = null) }
    }

    /* Group options */

    fun handleConnectIdentities(action: ConversationListUiAction.ConnectIdentities) {
        messagesUiState.update {
            it.copy(
                uiSheet = MessageListUiSheet.ConnectIdentities(
                    action.identities
                )
            )
        }
    }

    fun handleConnectToIdentity(action: ConversationListUiAction.ConnectToIdentity) {
        uiState.value.ownerSession?.odinId?.let { currentUser ->
            val url = currentUser.buildConnectToIdentityUrl(action.odinId)
            sendEvent(ConversationListUiEvent.OpenUrl(url))
        }
    }

    fun handleOpenConnectionRequestInOwnerConsole(action: ConversationListUiAction.OpenConnectionRequestInOwnerConsole) {
        uiState.value.ownerSession?.odinId?.let { currentUser ->
            val url =
                "https://${currentUser.domainName}/owner/connections/${action.odinId.domainName}"
            sendEvent(ConversationListUiEvent.OpenUrl(url))
        }
    }

    fun handleOpenSendConnectionRequestDialog(action: ConversationListUiAction.OpenSendConnectionRequestDialog) {
        // The Connect-identities sheet hands off here; the Connect sheet replaces it.
        messagesUiState.update { it.copy(uiSheet = null) }
        sendEvent(ConversationListUiEvent.OpenSendConnectionRequestDialog(action.odinId))
    }

    /* Conversation options */
    fun handleShowConversationSettings(action: ConversationListUiAction.ShowConversationSettings) {
        val conversation = action.conversation
        // A 1:1 conversation's "info" is the contact — open the full contact-detail screen
        // (keyed by the peer's odinId) instead of a separate conversation-overview screen.
        // Groups go to group settings; note-to-self has no contact, so it keeps the settings screen.
        // `participants` is the raw recipient list and includes the owner, so the peer is the
        // first participant that is NOT the current user — otherwise tapping the header could
        // open the owner's own contact detail instead of the person they're chatting with.
        val ownerOdinId = uiState.value.ownerSession?.odinId
        val peerOdinId = conversation.participants.firstOrNull { it != ownerOdinId }?.domainName
        if (conversation.isGroupConversation) {
            sendEvent(NavigateToGroupSettings(action.conversation.id.toString()))
        } else if (!conversation.isWithSelf && peerOdinId != null) {
            sendEvent(NavigateToContactInfo(peerOdinId))
        } else {
            sendEvent(NavigateToConversationSettings(action.conversation.id.toString()))
        }
    }

    fun handleIntroduceEveryone(action: ConversationListUiAction.IntroduceEveryone) {
        introduceEveryone(action.conversationId)
    }

    fun handleIntroduceSendAnyway(action: ConversationListUiAction.IntroduceSendAnyway) {
        scope.launch {
            uiState.update { it.copy(uiDialog = null) }
            conversationService.introduceEveryone(action.conversationId, action.message)
            sendEvent(ShowInfoMessage(MR.string.chat_group_introduce_everyone_status))
        }
    }

    fun handleIntroduceSendReadyOnly(action: ConversationListUiAction.IntroduceSendReadyOnly) {
        scope.launch {
            uiState.update { it.copy(uiDialog = null) }
            if (action.readyRecipients.isEmpty()) {
                // No-op — the dialog should not have allowed this, but be defensive.
                sendEvent(ShowErrorMessage(MR.string.chat_error_no_ready_recipients))
                return@launch
            }
            conversationService.introduceRecipients(
                conversationId = action.conversationId,
                recipients = action.readyRecipients,
                message = action.message,
            )
            sendEvent(ShowInfoMessage(MR.string.chat_group_introduce_everyone_status))
        }
    }

    /**
     * Re-run preflight from the dialog's "Check again" affordance and swap in
     * the fresh result. Three outcomes:
     *  - preflight itself failed (null): leave the dialog exactly as it was, so
     *    a network blip doesn't erase what the user was reading.
     *  - everything is Ready now: send, same as if the first check had passed.
     *  - still mixed: replace the dialog's result so the list re-renders with
     *    the new per-recipient reasons.
     */
    fun handleIntroduceRetryPreflight(action: ConversationListUiAction.IntroduceRetryPreflight) {
        scope.launch {
            uiState.update {
                it.copy(inFlightOperationLabel = MR.string.chat_introduce_preflight_in_progress)
            }
            val preflight = conversationService.previewIntroduceEveryone(action.conversationId)
            uiState.update { it.copy(inFlightOperationLabel = null) }
            if (preflight == null) return@launch
            if (preflight.allReady) {
                uiState.update { it.copy(uiDialog = null) }
                conversationService.introduceEveryone(action.conversationId, action.message)
                sendEvent(ShowInfoMessage(MR.string.chat_group_introduce_everyone_status))
                return@launch
            }
            uiState.update { state ->
                val dialog = state.uiDialog as? ConversationListUiDialog.IntroducePreflight
                    ?: return@update state
                state.copy(uiDialog = dialog.copy(result = preflight))
            }
        }
    }

    fun handleIntroduceCancel() {
        uiState.update { it.copy(uiDialog = null) }
    }

    fun handleArchiveConversation(action: ConversationListUiAction.ArchiveConversation) {
        scope.launch {
            try {
                conversationService.archiveConversation(action.conversationId)
                if (!action.isUndo) sendEvent(
                    ShowInfoMessage(
                        res = MR.string.chat_conversation_archived_confirmation,
                        actionLabel = MR.string.action_undo,
                        action = ConversationListUiAction.UnarchiveConversation(
                            conversationId = action.conversationId,
                            isUndo = true,
                        ),
                    )
                )
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to archive conversation: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_archive_conversation, e))
            }
        }
    }

    fun handleUnarchiveConversation(action: ConversationListUiAction.UnarchiveConversation) {
        scope.launch {
            try {
                conversationService.unarchiveConversation(action.conversationId)
                if (!action.isUndo) sendEvent(
                    ShowInfoMessage(
                        res = MR.string.chat_conversation_restored_confirmation,
                        actionLabel = MR.string.action_undo,
                        action = ConversationListUiAction.ArchiveConversation(
                            conversationId = action.conversationId,
                            isUndo = true,
                        ),
                    )
                )
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to unarchive conversation: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_unarchive_conversation, e))
            }
        }
    }

    fun handleShowArchivedMessagesClicked() {
        uiState.update { it.copy(showArchived = true) }
    }

    fun handleArchiveBackClicked() {
        uiState.update { it.copy(showArchived = false) }
    }

    fun handleClearConversation(action: ConversationListUiAction.ClearConversation) {
        scope.launch {
            try {
                conversationService.clearConversation(action.conversationId)
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to clear conversation: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_clear_conversation, e))
            }
        }
    }

    fun handleDeleteConversation(action: ConversationListUiAction.DeleteConversation) {
        uiState.update {
            it.copy(uiDialog = ConversationListUiDialog.DeleteConversation(action.conversationId))
        }
    }

    fun handleConfirmDeleteConversation(action: ConversationListUiAction.ConfirmDeleteConversation) {
        scope.launch {
            runDeleteConversationFlow(
                conversationId = action.conversationId,
                leaveFirst = false,
                overlayLabel = MR.string.chat_conversation_deleting_in_progress,
            )
        }
    }

    fun handleConfirmLeaveAndDeleteConversation(action: ConversationListUiAction.ConfirmLeaveAndDeleteConversation) {
        scope.launch {
            runDeleteConversationFlow(
                conversationId = action.conversationId,
                leaveFirst = true,
                overlayLabel = MR.string.chat_conversation_leaving_and_deleting_in_progress,
            )
        }
    }

    fun handleAcceptRejoin(action: ConversationListUiAction.AcceptRejoin) {
        scope.launch {
            try {
                conversationService.acceptRejoin(action.conversationId)
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to accept rejoin: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_accept_rejoin, e))
            }
        }
    }

    fun handleDeclineRejoin(action: ConversationListUiAction.DeclineRejoin) {
        scope.launch {
            try {
                conversationService.declineRejoin(action.conversationId)
                conversationStream.onConversationLeft(action.conversationId)
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to decline rejoin: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_decline_rejoin, e))
            }
        }
    }

    fun handleBlockUser(action: ConversationListUiAction.BlockUser) {
        uiState.value.ownerSession?.odinId?.let { currentUser ->
            val url = currentUser.buildBlockUrl(action.authorOdinId)
            sendEvent(ConversationListUiEvent.OpenUrl(url))
        }
    }

    fun handleReportContent(action: ConversationListUiAction.ReportContent) {
        scope.launch {
            val author = action.authorOdinId
            val url = if (author != null) reportUrlFor(author) else ReportingUrlProvider.DEFAULT_REPORT_URL
            sendEvent(if (url != null) ConversationListUiEvent.OpenReport(url) else ConversationListUiEvent.ReportUnavailable)
        }
    }

    private fun introduceEveryone(conversationId: Uuid) {
        scope.launch {
            val defaultMessage =
                "${uiState.value.ownerSession?.displayName ?: "Unknown"} has added you to group chat"
            // Show the in-flight overlay during preflight — without this the user
            // sees nothing for ~hundreds of ms and the app feels stuck.
            uiState.update { it.copy(inFlightOperationLabel = MR.string.chat_introduce_preflight_in_progress) }
            // Best-effort preflight: if every recipient is Ready, proceed silently
            // as before; if any recipient is non-Ready, surface a dialog so the
            // user can choose Send anyway / Skip and send to the rest / Cancel.
            // If preflight itself fails (returns null), fall through to the
            // existing send-everyone path — preflight is advisory, not enforcing.
            val preflight = conversationService.previewIntroduceEveryone(conversationId)
            // Always clear the overlay before doing anything follow-up; the dialog
            // (if shown) draws on top of the conversation view, not the overlay.
            uiState.update { it.copy(inFlightOperationLabel = null) }
            if (preflight == null || preflight.allReady) {
                conversationService.introduceEveryone(conversationId, defaultMessage)
                sendEvent(ShowInfoMessage(MR.string.chat_group_introduce_everyone_status))
                return@launch
            }
            // Some recipients are not ready; let the user decide.
            uiState.update {
                it.copy(
                    uiDialog = ConversationListUiDialog.IntroducePreflight(
                        conversationId = conversationId,
                        message = defaultMessage,
                        result = preflight,
                    )
                )
            }
        }
    }

    /**
     * Combined delete (and optional leave-first) flow. Drives the in-flight overlay
     * via [ConversationListUiState.inFlightOperationLabel], runs the service ops,
     * then reconciles UI state (drops the row from the in-memory list, pops the
     * detail pane if the deleted conversation was open, fires the snackbar).
     *
     * @param leaveFirst when true, calls [ConversationService.leaveGroup] before
     *                   the delete. Required when the user is still an active
     *                   member of a group conversation; the service-side delete
     *                   guard otherwise rejects with IllegalStateException.
     */
    private suspend fun runDeleteConversationFlow(
        conversationId: Uuid,
        leaveFirst: Boolean,
        overlayLabel: org.jetbrains.compose.resources.StringResource,
    ) {
        uiState.update { it.copy(inFlightOperationLabel = overlayLabel) }
        try {
            if (leaveFirst) {
                // Mirror GroupSettingsViewModel.LeaveGroupConfirm logic so a sole-admin
                // with no reachable non-admin still goes through the local-only branch.
                val enriched = uiState.value.activeConversations
                    .find { it.conversation.id == conversationId }
                val conversation = enriched?.conversation
                val currentUser = credentialsManager.requireActiveCredentials().domain
                val isSoleAdmin = conversation != null
                        && conversation.isCurrentUserAdmin(currentUser)
                        && conversation.admins.size == 1
                val hasReachableNonAdmin = enriched != null && enriched.participants.any {
                    it.connectionState ==
                            id.homebase.core.contacts.ContactConnectionState.Connected
                            && conversation?.isCurrentUserAdmin(it.odinId) == false
                }
                val forceLocalOnly = isSoleAdmin && !hasReachableNonAdmin
                conversationService.leaveGroup(
                    conversationId = conversationId,
                    forceLocalOnly = forceLocalOnly,
                )
            }
            conversationService.deleteConversation(conversationId)

            // Drop the row from the in-memory list immediately and tell the stream
            // to keep it filtered across reloads — see ConversationStream.deletedIds.
            conversationStream.onConversationDeleted(conversationId)

            val close = uiState.value.selectedConversationId == conversationId
            uiState.update { it.copy(inFlightOperationLabel = null) }
            // ClearSelection owns the whole close: the id, the message list, the per-convo job
            // and the frozen unread boundary, which it can only drop while the id is still set.
            if (close) {
                // Closing a chat saves what is typed as its draft.
                messageInputTextState.clear()
                dispatch(ConversationListUiAction.ClearSelection)
            }
            sendEvent(ShowInfoMessage(MR.string.chat_conversation_deleted_confirmation))
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = "ConversationListViewModel") {
                "Failed to delete conversation (leaveFirst=$leaveFirst): ${e.message}"
            }
            uiState.update { it.copy(inFlightOperationLabel = null) }
            sendEvent(ShowErrorMessage(MR.string.chat_error_delete_conversation, e))
        }
    }
}
