package id.homebase.chat.conversationlist

import id.homebase.core.contacts.BlockUserViewModel
import id.homebase.core.contacts.rememberBlockUser
import id.homebase.core.util.failureText
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionLayout
import id.homebase.core.ui.viewerOverScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDragHandle
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.MutableThreePaneScaffoldState
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneExpansionAnchor
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.rememberPaneExpansionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.backhandler.PredictiveBackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.chat.archivedconversations.ArchivedConversationsViewModel
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.widget.SendFileSheet
import id.homebase.chat.widget.ChatListCaptureOverlay
import id.homebase.chat.widget.ChatMediaViewer
import id.homebase.chat.widget.ConversationAttachmentEditor
import id.homebase.chat.widget.rememberAttachmentLaunchers
import id.homebase.chat.widget.ConversationListPane
import id.homebase.chat.widget.paneTrailingEdge
import id.homebase.chat.widget.ConversationMessagesPane
import id.homebase.chat.widget.EmptyDetailPane
import id.homebase.chat.widget.NewUserWelcome
import id.homebase.chat.widget.NewUserWelcomePane
import id.homebase.chat.widget.isSearchingConversations
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.chat.widget.StickerCreatorSheet
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.api.common.OdinId
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.horizontalResizeCursor
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.text
import id.homebase.core.util.showSavedTo
import id.homebase.core.util.usesPointerUx
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.widget.DialogButtons
import id.homebase.core.widget.DialogCard
import id.homebase.core.widget.DialogText
import id.homebase.core.widget.DialogTitle
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.SnackbarAboveInput
import id.homebase.resources.MR
import id.homebase.resources.action_cannot_be_undone
import id.homebase.resources.cancel
import id.homebase.resources.copied_to_clipboard
import id.homebase.resources.chat_delete
import id.homebase.resources.chat_delete_conversation_title
import id.homebase.resources.chat_message_delete_dialog_title
import id.homebase.resources.live_share_enable_location_body
import id.homebase.resources.live_share_enable_location_cta
import id.homebase.resources.live_share_enable_location_title
import id.homebase.resources.chat_message_delete_for_everyone
import id.homebase.resources.chat_message_delete_for_me
import id.homebase.resources.chat_message_discard_draft
import id.homebase.resources.chat_conversation_deleting_in_progress
import id.homebase.resources.chat_introduce_preflight_body
import id.homebase.resources.chat_introduce_preflight_bullet
import id.homebase.resources.chat_introduce_preflight_check_again
import id.homebase.resources.chat_introduce_preflight_reason_certificate_invalid
import id.homebase.resources.chat_introduce_preflight_reason_connection_refused
import id.homebase.resources.chat_introduce_preflight_reason_needs_repair
import id.homebase.resources.chat_introduce_preflight_reason_not_configured
import id.homebase.resources.chat_introduce_preflight_reason_not_confirmed
import id.homebase.resources.chat_introduce_preflight_reason_not_connected
import id.homebase.resources.chat_introduce_preflight_reason_not_permitted
import id.homebase.resources.chat_introduce_preflight_reason_not_recognized
import id.homebase.resources.chat_introduce_preflight_reason_not_supported
import id.homebase.resources.chat_introduce_preflight_reason_ready
import id.homebase.resources.chat_introduce_preflight_reason_rejected
import id.homebase.resources.chat_introduce_preflight_reason_requires_upgrade
import id.homebase.resources.chat_introduce_preflight_reason_sender_connection_invalid
import id.homebase.resources.chat_introduce_preflight_reason_timed_out
import id.homebase.resources.chat_introduce_preflight_reason_unknown
import id.homebase.resources.chat_introduce_preflight_reason_unreachable
import id.homebase.resources.chat_introduce_preflight_reason_unresolvable
import id.homebase.resources.chat_introduce_preflight_reason_upgrade_in_progress
import id.homebase.resources.chat_introduce_preflight_send_anyway
import id.homebase.resources.chat_introduce_preflight_skip_and_send
import id.homebase.resources.chat_introduce_preflight_title
import id.homebase.resources.chat_leave_and_delete
import id.homebase.resources.chat_leave_and_delete_conversation_text
import id.homebase.resources.chat_leave_and_delete_conversation_title
import id.homebase.resources.chat_select_a_conversation
import id.homebase.resources.chat_select_a_conversation_hint
import id.homebase.resources.discard
import id.homebase.resources.error_unknown
import id.homebase.resources.file_share_failed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

private const val LIST_PANE_MIN_PERCENT = 25
private const val LIST_PANE_MAX_PERCENT = 50
private val SPLITTER_HIT_WIDTH = 8.dp

/**
 * showSnackbar defaults to `Indefinite` whenever an action label is set, which pins the
 * snackbar over the FAB and blocks every later snackbar on its mutex until the user taps
 * the action — so the duration is always explicit here.
 */
internal suspend fun SnackbarHostState.showTimedSnackbar(
    message: String,
    actionLabel: String?,
): SnackbarResult = showSnackbar(
    message = message,
    actionLabel = actionLabel,
    duration = SnackbarDuration.Short,
)

@Composable
fun ConversationListScreen(
    viewModel: ConversationListViewModel,
    archivedConversationsViewModel: ArchivedConversationsViewModel,
    extendPermissionViewModel: ExtendPermissionViewModel,
    blockUserViewModel: BlockUserViewModel,
    onOpenConnectRequest: (OdinId) -> Unit,
    /** Supplied by homebase-core, which owns the Connect sheet and the review it embeds. */
    connectRequestSheet: @Composable (SnackbarHostState) -> Unit,
    onNavigateBack: () -> Unit,
    onNavigateToSettingsScreen: () -> Unit,
    onNavigateToNewConversation: () -> Unit,
    onNavigateToLiveLocationMap: () -> Unit = {},
    onNavigateToLocationSetup: () -> Unit = {},
    onNavigateToShareLocation: (conversationId: String) -> Unit = {},
    onNavigateToShareContact: (conversationId: String) -> Unit = {},
    onNavigateToContactInfo: (odinId: String) -> Unit,
    onNavigateToConversationSettings: (conversationId: String) -> Unit,
    onNavigateToGroupSettings: (conversationId: String) -> Unit,
    onNavigateToMessageInfo: (conversationId: Uuid, messageId: Uuid, fileId: Uuid) -> Unit,
    onNavigateToCropper: (requestId: Uuid) -> Unit = {},
    onNavigateToDrawer: (requestId: Uuid) -> Unit = {},
    onComposerVisibilityChanged: (Boolean) -> Unit = {},
    onSaveContactCard: (card: ContactCardDescriptor, alreadySaved: Boolean) -> Unit = { _, _ -> },
    onOpenFileShare: (sharer: OdinId?, circleId: Uuid) -> Unit = { _, _ -> },
    onOpenMoments: (conversationId: Uuid, momentIds: List<Uuid>) -> Unit = { _, _ -> },
    onInviteFriend: (identity: String) -> Unit = {},
    onAddContact: () -> Unit = {},
    /** Hosts the new-conversation flow inside the list pane on an expanded window instead of
     *  pushing [onNavigateToNewConversation]. Null keeps the full-screen route on every width. */
    newConversationPane: (@Composable (
        onDismiss: () -> Unit,
        onConversationOpened: (Uuid) -> Unit,
    ) -> Unit)? = null,
) {
    val conversationsUiState by viewModel.uiState.collectAsStateWithLifecycle()
    val messagesUiState by viewModel.messagesUiState.collectAsStateWithLifecycle()
    val archivedUiState by archivedConversationsViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val fileSystemHandler = getUriHandler()
    // Web's popup blocker only allows a window opened in the tap itself, before the report address is known.
    var preparedReport by remember { mutableStateOf<Any?>(null) }
    val onAction: (ConversationListUiAction) -> Unit = remember(viewModel, fileSystemHandler) {
        { action ->
            if (action is ConversationListUiAction.ReportContent) preparedReport = fileSystemHandler.prepareOpenUrl()
            viewModel.onAction(action)
        }
    }
    var newConversationInPane by remember { mutableStateOf(false) }
    // Read through rememberUpdatedState: the event collector below is keyed on Unit, so a plain
    // capture would pin whatever width the first composition saw.
    val paneCapable = rememberUpdatedState(newConversationPane != null && isExpandedLayout())
    // Check for missing permissions and show dialog if needed
    ExtendPermissionDialog(
        viewModel = extendPermissionViewModel,
        onCancel = { viewModel.onAction(ConversationListUiAction.ClearSelection) },
    )
    // Optional Stickers-drive extend-permissions dialog. Driven lazily — it only
    // surfaces once the user enters the sticker feature (opens the tray or saves/imports
    // a sticker), which calls recheckPermissions() on this VM. Mirrors how Moments
    // renders ExtendPermissionDialog for its on-demand drive.
    ExtendPermissionDialog(viewModel = viewModel.stickerExtendPermissionViewModel)
    val stickerCreateState by viewModel.stickerCreateState.collectAsStateWithLifecycle()
    stickerCreateState?.let { state ->
        StickerCreatorSheet(
            state = state,
            onSelect = { viewModel.onAction(ConversationListUiAction.SelectStickerVariant(it)) },
            onSend = { viewModel.onAction(ConversationListUiAction.ConfirmStickerCreate) },
            onCancel = { viewModel.onAction(ConversationListUiAction.DismissStickerCreate) },
        )
    }
    val blockUser = rememberBlockUser(blockUserViewModel, snackbarHostState)
    LaunchedEffect(Unit) {
        extendPermissionViewModel.navigateAwayRequest.collect {
            viewModel.onAction(ConversationListUiAction.ClearSelection)
        }
    }

    LaunchedEffect(Unit) {
        val saveFailed: (Throwable) -> Unit = { error -> scope.launch { snackbarHostState.showSaveFailed(error.failureText()) } }
        viewModel.uiEvents.collect { event ->
            when (event) {
                is ConversationListUiEvent.NavigateBack -> onNavigateBack()

                is ConversationListUiEvent.ShowErrorMessage -> {
                    val text = (event.reason?.text() ?: event.detail)?.let { detail ->
                        TranslationUtil.getString(
                            event.res,
                            detail.ifBlank { TranslationUtil.getString(MR.string.error_unknown) },
                        )
                    } ?: TranslationUtil.getString(event.res)
                    scope.launch { snackbarHostState.showSnackbar(message = text) }
                }

                is ConversationListUiEvent.ShowInfoMessage -> {
                    val text = TranslationUtil.getString(event.res)
                    val actionLabel = event.actionLabel?.let { TranslationUtil.getString(it) }
                    // Launched on `scope` rather than awaited inline: showSnackbar suspends for
                    // the snackbar's whole visible life, and blocking the collector would stall
                    // every event queued behind it.
                    scope.launch {
                        val result = snackbarHostState.showTimedSnackbar(text, actionLabel)
                        if (result == SnackbarResult.ActionPerformed) {
                            event.action?.let(viewModel::onAction)
                        }
                    }
                }

                is ConversationListUiEvent.NavigateToNewConversation ->
                    if (paneCapable.value) newConversationInPane = true
                    else onNavigateToNewConversation()

                is ConversationListUiEvent.NavigateToLiveLocationMap -> onNavigateToLiveLocationMap()

                is ConversationListUiEvent.NavigateToLocationSetup -> onNavigateToLocationSetup()

                is ConversationListUiEvent.NavigateToShareLocation ->
                    onNavigateToShareLocation(event.conversationId)

                is ConversationListUiEvent.NavigateToShareContact ->
                    onNavigateToShareContact(event.conversationId)

                is ConversationListUiEvent.NavigateToContactInfo ->
                    onNavigateToContactInfo(event.odinId)

                is ConversationListUiEvent.NavigateToGroupSettings ->
                    onNavigateToGroupSettings(event.conversationId)

                is ConversationListUiEvent.NavigateToConversationSettings ->
                    onNavigateToConversationSettings(event.conversationId)

                is ConversationListUiEvent.NavigateToMessageInfo -> onNavigateToMessageInfo(
                    event.message.conversationId,
                    event.message.id,
                    event.message.fileId,
                )

                is ConversationListUiEvent.ShareText -> fileSystemHandler.shareText(
                    event.text,
                    onCopied = {
                        scope.launch {
                            snackbarHostState.showSnackbar(TranslationUtil.getString(MR.string.copied_to_clipboard))
                        }
                    },
                )

                is ConversationListUiEvent.ShareFile -> fileSystemHandler.shareFile(
                    file = Path(event.filePath),
                    onError = { error ->
                        scope.launch {
                            val fallback = error.message
                                ?: TranslationUtil.getString(MR.string.error_unknown)
                            val msg = TranslationUtil.getString(
                                MR.string.file_share_failed,
                                fallback,
                            )
                            snackbarHostState.showSnackbar(msg)
                        }
                    },
                )

                is ConversationListUiEvent.OpenFile ->
                    fileSystemHandler.openFile(Path(event.filePath), showChooser = true)

                is ConversationListUiEvent.SaveFileToDevice -> fileSystemHandler.saveFile(
                    file = Path(event.filePath),
                    suggestedName = event.suggestedName,
                    deleteAfter = false,
                    onSuccess = { location -> scope.launch { snackbarHostState.showSavedTo(location) } },
                    onError = saveFailed,
                )

                is ConversationListUiEvent.OfferRefusedSave -> fileSystemHandler.offerRefused(event.refused, onError = saveFailed)

                is ConversationListUiEvent.FileSaved -> scope.launch { snackbarHostState.showSavedTo(event.location) }

                is ConversationListUiEvent.OpenUrl -> fileSystemHandler.openUrl(event.url)

                is ConversationListUiEvent.OpenReport -> {
                    fileSystemHandler.openPreparedUrlInApp(preparedReport, event.url)
                    preparedReport = null
                }

                is ConversationListUiEvent.ReportUnavailable -> {
                    fileSystemHandler.closePreparedUrl(preparedReport)
                    preparedReport = null
                    OpenUrlFailures.report()
                }

                is ConversationListUiEvent.AskToBlock -> blockUser(event.odinId)

                is ConversationListUiEvent.OpenSendConnectionRequestDialog ->
                    onOpenConnectRequest(event.odinId)

                is ConversationListUiEvent.NavigateToCropper -> onNavigateToCropper(event.requestId)

                is ConversationListUiEvent.NavigateToDrawer -> onNavigateToDrawer(event.requestId)

                is ConversationListUiEvent.NavigateToSaveContactCard ->
                    onSaveContactCard(event.descriptor, event.alreadySaved)

                is ConversationListUiEvent.NavigateToFileShare -> onOpenFileShare(event.sharer, event.circleId)
                is ConversationListUiEvent.NavigateToMoments -> onOpenMoments(event.conversationId, event.momentIds)
            }
        }
    }

    connectRequestSheet(snackbarHostState)

    when (val dialog = conversationsUiState.uiDialog) {
        null -> {}
        is ConversationListUiDialog.SendFile -> SendFileSheet(
            dialog = dialog,
            onPick = { viewModel.onAction(ConversationListUiAction.SendFileTo(it)) },
            onDismiss = { viewModel.onAction(ConversationListUiAction.CancelSendFile) },
        )
        is ConversationListUiDialog.DeleteMessage -> {
            Dialog(onDismissRequest = { viewModel.dialogClosed() }) {
                DialogCard(
                    buttons = {
                        DialogButtons(
                            primaryText = stringResource(MR.string.chat_message_delete_for_me),
                            onPrimaryClick = {
                                viewModel.onAction(
                                    ConversationListUiAction.DeleteMessageForMe(
                                        dialog.messageId
                                    )
                                )
                                viewModel.dialogClosed()
                            },
                            secondaryText = if (dialog.allowDeleteForEveryone) stringResource(
                                MR.string.chat_message_delete_for_everyone
                            )
                            else null,
                            onSecondaryClick = {
                                if (dialog.allowDeleteForEveryone) {
                                    viewModel.onAction(
                                        ConversationListUiAction.DeleteMessageForEveryone(
                                            dialog.messageId
                                        )
                                    )
                                    viewModel.dialogClosed()
                                }
                            },
                            tertiaryText = stringResource(MR.string.cancel),
                            onTertiaryClick = { viewModel.dialogClosed() },
                            showButtonsVertically = true
                        )
                    }) {
                    DialogTitle(
                        text = stringResource(MR.string.chat_message_delete_dialog_title),
                    )
                }
            }
        }

        is ConversationListUiDialog.EnableLocationForShare -> {
            Dialog(onDismissRequest = { viewModel.dialogClosed() }) {
                DialogCard(
                    buttons = {
                        DialogButtons(
                            primaryText = stringResource(MR.string.live_share_enable_location_cta),
                            onPrimaryClick = {
                                viewModel.onAction(ConversationListUiAction.OpenLocationSetup)
                                viewModel.dialogClosed()
                            },
                            tertiaryText = stringResource(MR.string.cancel),
                            onTertiaryClick = { viewModel.dialogClosed() },
                            showButtonsVertically = true,
                        )
                    }) {
                    DialogTitle(text = stringResource(MR.string.live_share_enable_location_title))
                    DialogText(text = stringResource(MR.string.live_share_enable_location_body))
                }
            }
        }

        is ConversationListUiDialog.DeleteConversation -> {
            // Detect "group I'm still an active member of" — in that case, surface
            // a combined "Leave & delete" action instead of plain delete (which the
            // service would reject with IllegalStateException). The user no longer
            // has to leave first in a separate step.
            val convo = conversationsUiState.activeConversations
                .find { it.conversation.id == dialog.conversationId }?.conversation
            val needsLeaveFirst = convo != null
                && convo.isGroupConversation
                && convo.conversationState == id.homebase.chat.data.ConversationState.Active

            Dialog(onDismissRequest = { viewModel.dialogClosed() }) {
                DialogCard(
                    buttons = {
                        DialogButtons(
                            primaryText = stringResource(
                                if (needsLeaveFirst) MR.string.chat_leave_and_delete
                                else MR.string.chat_delete
                            ),
                            onPrimaryClick = {
                                if (needsLeaveFirst) {
                                    viewModel.onAction(
                                        ConversationListUiAction.ConfirmLeaveAndDeleteConversation(
                                            dialog.conversationId
                                        )
                                    )
                                } else {
                                    viewModel.onAction(
                                        ConversationListUiAction.ConfirmDeleteConversation(
                                            dialog.conversationId
                                        )
                                    )
                                }
                                viewModel.dialogClosed()
                            },
                            secondaryText = stringResource(MR.string.cancel),
                            onSecondaryClick = { viewModel.dialogClosed() },
                        )
                    }) {
                    DialogTitle(
                        text = stringResource(
                            if (needsLeaveFirst) MR.string.chat_leave_and_delete_conversation_title
                            else MR.string.chat_delete_conversation_title
                        ),
                    )
                    DialogText(
                        text = stringResource(
                            if (needsLeaveFirst) MR.string.chat_leave_and_delete_conversation_text
                            else MR.string.action_cannot_be_undone
                        ),
                    )
                }
            }
        }

        is ConversationListUiDialog.DiscardDraft -> {
            Dialog(onDismissRequest = { viewModel.dialogClosed() }) {
                DialogCard(
                    buttons = {
                        DialogButtons(
                            primaryText = stringResource(MR.string.discard),
                            onPrimaryClick = {
                                viewModel.onAction(
                                    ConversationListUiAction.EditMessage(
                                        messageId = dialog.messageId,
                                        versionTag = dialog.versionTag,
                                        ignoreDraft = true
                                    )
                                )
                                viewModel.dialogClosed()
                            },
                            secondaryText = stringResource(MR.string.cancel),
                            onSecondaryClick = {
                                viewModel.dialogClosed()
                            },
                        )
                    }) {
                    DialogTitle(
                        text = stringResource(MR.string.chat_message_discard_draft),
                    )
                    DialogText(
                        text = stringResource(MR.string.action_cannot_be_undone),
                    )
                }
            }
        }

        is ConversationListUiDialog.IntroducePreflight -> {
            // Build a per-recipient list with status-specific reasons. Recipients are
            // looked up against the enriched contacts on the active conversation so the
            // displayed name matches the rest of the UI ("Bob" instead of "bob.demo.rocks");
            // we fall back to the raw domain when there's no contact match.
            val convo = conversationsUiState.activeConversations
                .find { it.conversation.id == dialog.conversationId }
            val nameFor: (id.homebase.api.common.OdinId) -> String = { odinId ->
                convo?.participants?.firstOrNull { it.odinId == odinId }?.name
                    ?: odinId.domainName
            }
            IntroducePreflightDialog(
                dialog = dialog,
                nameFor = nameFor,
                onSendAnyway = {
                    viewModel.onAction(
                        ConversationListUiAction.IntroduceSendAnyway(
                            conversationId = dialog.conversationId,
                            message = dialog.message,
                        )
                    )
                },
                onSendReadyOnly = {
                    viewModel.onAction(
                        ConversationListUiAction.IntroduceSendReadyOnly(
                            conversationId = dialog.conversationId,
                            readyRecipients = dialog.result.readyRecipients,
                            message = dialog.message,
                        )
                    )
                },
                onCheckAgain = {
                    viewModel.onAction(
                        ConversationListUiAction.IntroduceRetryPreflight(
                            conversationId = dialog.conversationId,
                            message = dialog.message,
                        )
                    )
                },
                onCancel = {
                    viewModel.onAction(ConversationListUiAction.IntroduceCancel)
                },
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ConversationListUi(
            snackbarHostState = snackbarHostState,
            uiState = conversationsUiState,
            messagesUiState = messagesUiState,
            archivedConversationsUiState = archivedUiState,
            conversationSearchTextFieldState = viewModel.conversationSearchTextState,
            messageInputTextFieldState = viewModel.messageInputTextState,
            messagesSearchTextState = viewModel.messagesSearchTextState,
            onUiAction = onAction,
            onNavigateToSettingsScreen = onNavigateToSettingsScreen,
            onInviteFriend = onInviteFriend,
            onAddContact = onAddContact,
            newConversationPane = newConversationPane,
            showNewConversationPane = newConversationInPane,
            onNewConversationPaneDismissed = { newConversationInPane = false },
            onComposerVisibilityChanged = onComposerVisibilityChanged,
        )

        ChatListCaptureOverlay(messagesUiState = messagesUiState, onUiAction = onAction)

        conversationsUiState.inFlightOperationLabel?.let { label ->
            InFlightOperationOverlay(label)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun InFlightOperationOverlay(label: org.jetbrains.compose.resources.StringResource) {
    // Mirrors LeavingGroupOverlay in GroupSettingsScreen — full-screen scrim
    // + spinner so the user gets visible feedback that the delete is running,
    // and double-taps are absorbed.
    @Suppress("DEPRECATION")
    BackHandler(enabled = true) { /* no-op while deleting */ }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) { awaitPointerEvent() }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator()
                Text(
                    text = stringResource(label),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * Confirmation dialog shown when the introduction preflight reports any non-Ready
 * recipients. Lists each affected recipient with a human-readable reason and gives
 * the user three choices: send anyway with the original list, skip the non-Ready
 * recipients and send to the rest, or cancel.
 *
 * "Send anyway" still passes the FULL original recipient list to the server —
 * preflight is advisory; the server's outbox retries the actual failures in the
 * background.
 *
 * A fourth, conditional affordance ("Check again") appears inline under the list
 * when any entry is retryable; it re-runs preflight rather than sending.
 */
@Composable
private fun IntroducePreflightDialog(
    dialog: ConversationListUiDialog.IntroducePreflight,
    nameFor: (id.homebase.api.common.OdinId) -> String,
    onSendAnyway: () -> Unit,
    onSendReadyOnly: () -> Unit,
    onCheckAgain: () -> Unit,
    onCancel: () -> Unit,
) {
    val nonReady = dialog.result.nonReady
    val readyCount = dialog.result.readyRecipients.size
    Dialog(onDismissRequest = onCancel) {
        DialogCard(
            buttons = {
                DialogButtons(
                    primaryText = stringResource(MR.string.chat_introduce_preflight_send_anyway),
                    onPrimaryClick = onSendAnyway,
                    // Only offer "Skip & send to ready" when there's actually a Ready
                    // subset — if nobody passed preflight, this option is a no-op.
                    secondaryText = if (readyCount > 0) {
                        stringResource(MR.string.chat_introduce_preflight_skip_and_send)
                    } else null,
                    onSecondaryClick = if (readyCount > 0) {
                        onSendReadyOnly
                    } else null,
                    tertiaryText = stringResource(MR.string.cancel),
                    onTertiaryClick = onCancel,
                    showButtonsVertically = true,
                )
            }
        ) {
            DialogTitle(
                text = stringResource(MR.string.chat_introduce_preflight_title),
            )
            DialogText(
                text = stringResource(MR.string.chat_introduce_preflight_body),
            )
            // Per-recipient reasons. Compact list — one row per non-Ready recipient.
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                nonReady.forEach { entry ->
                    val name = nameFor(entry.recipient)
                    // `entry.detail` is deliberately NOT rendered — it carries raw
                    // server/exception text and is for logs and support only
                    // (ConnectionIntroductionProvider already logs the full row).
                    val reason = stringResource(entry.status.reasonResource(), name)
                    // Build the bullet-prefixed line via stringResource so the
                    // bullet character itself is localized (and so the line we
                    // pass to Text below is an identifier, not a literal — the
                    // architecture konsist test forbids in-Composable string
                    // literals at the Text call site).
                    val bulletLine = stringResource(
                        MR.string.chat_introduce_preflight_bullet,
                        reason,
                    )
                    Text(
                        text = bulletLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                // Retry is offered on the aggregate `canRetry` (server's IsTransient,
                // falling back to the per-status default) — never on specific status
                // values, so a status we don't know yet still gets the right
                // affordance. Statuses that need a human to act first (permission not
                // granted, connection unconfirmed, connection broken) are not
                // retryable and deliberately show no button: the copy is the remedy.
                if (dialog.result.hasRetryableRecipient) {
                    TextButton(
                        onClick = onCheckAgain,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(text = stringResource(MR.string.chat_introduce_preflight_check_again))
                    }
                }
            }
        }
    }
}

/** Maps a preflight status to its localized per-recipient reason string. The
 *  caller passes the recipient's display name as the format arg `%1$s`.
 *
 *  Wording only — the dialog's *affordances* come from
 *  [id.homebase.api.client.connections.RecipientPreflightStatus.canRetry] and
 *  `effectiveRemedyActor`, so an unrecognized future status still behaves
 *  sensibly. Shared with the group-settings inline label
 *  (`introductionPreflightInlineLabel`) so both surfaces always say the same
 *  thing about the same status.
 *
 *  ONLY [IntroductionsNotPermitted] may render as "doesn't allow introductions
 *  from you" — it is the sole status that reflects a decision by the recipient. */
private fun id.homebase.api.client.connections.IntroductionPreflightStatus.reasonResource():
    org.jetbrains.compose.resources.StringResource = when (this) {
    id.homebase.api.client.connections.IntroductionPreflightStatus.Ready ->
        // Should never appear in the dialog, but provide a sensible default anyway.
        MR.string.chat_introduce_preflight_reason_ready
    id.homebase.api.client.connections.IntroductionPreflightStatus.NotConnected ->
        MR.string.chat_introduce_preflight_reason_not_connected
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientNotConfigured ->
        MR.string.chat_introduce_preflight_reason_not_configured
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientRequiresUpgrade ->
        MR.string.chat_introduce_preflight_reason_requires_upgrade
    id.homebase.api.client.connections.IntroductionPreflightStatus.IntroductionsNotPermitted ->
        MR.string.chat_introduce_preflight_reason_not_permitted
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientRejected ->
        MR.string.chat_introduce_preflight_reason_rejected
    id.homebase.api.client.connections.IntroductionPreflightStatus.Unreachable ->
        MR.string.chat_introduce_preflight_reason_unreachable
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientConnectionNotConfirmed ->
        // A pending step, not a refusal and not an error — see the string.
        MR.string.chat_introduce_preflight_reason_not_confirmed
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientDoesNotRecognizeConnection ->
        // Also the blocked case; worded identically to the other broken-connection
        // states so a block stays indistinguishable from a stale record.
        MR.string.chat_introduce_preflight_reason_not_recognized
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientConnectionNeedsRepair ->
        MR.string.chat_introduce_preflight_reason_needs_repair
    id.homebase.api.client.connections.IntroductionPreflightStatus.SenderConnectionInvalid ->
        // Our fault, not theirs — the string says "your saved connection details".
        MR.string.chat_introduce_preflight_reason_sender_connection_invalid
    id.homebase.api.client.connections.IntroductionPreflightStatus.PreflightNotSupported ->
        MR.string.chat_introduce_preflight_reason_not_supported
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientUpgradeInProgress ->
        MR.string.chat_introduce_preflight_reason_upgrade_in_progress
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientUnresolvable ->
        MR.string.chat_introduce_preflight_reason_unresolvable
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientCertificateInvalid ->
        MR.string.chat_introduce_preflight_reason_certificate_invalid
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientTimedOut ->
        MR.string.chat_introduce_preflight_reason_timed_out
    id.homebase.api.client.connections.IntroductionPreflightStatus.RecipientConnectionRefused ->
        MR.string.chat_introduce_preflight_reason_connection_refused
    id.homebase.api.client.connections.IntroductionPreflightStatus.UnknownError ->
        MR.string.chat_introduce_preflight_reason_unknown
}

// Plain fields, not state: written and read only while composing the detail pane.
private class LastOpenDetail {
    var detail: ChatDetail.Open? = null
    var messages: MessageListUiState = MessageListUiState()
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalComposeUiApi::class)
@Composable
fun ConversationListUi(
    snackbarHostState: SnackbarHostState,
    uiState: ConversationListUiState,
    messagesUiState: MessageListUiState,
    archivedConversationsUiState: ArchivedConversationsUiState,
    conversationSearchTextFieldState: TextFieldState,
    messageInputTextFieldState: RichTextState,
    messagesSearchTextState: TextFieldState,
    onUiAction: (ConversationListUiAction) -> Unit,
    onNavigateToSettingsScreen: () -> Unit,
    onInviteFriend: (identity: String) -> Unit = {},
    onAddContact: () -> Unit = {},
    newConversationPane: (@Composable (
        onDismiss: () -> Unit,
        onConversationOpened: (Uuid) -> Unit,
    ) -> Unit)? = null,
    showNewConversationPane: Boolean = false,
    onNewConversationPaneDismissed: () -> Unit = {},
    onComposerVisibilityChanged: (Boolean) -> Unit = {},
) {
    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val defaultDirective = calculatePaneScaffoldDirective(windowAdaptiveInfo)
    val isExpanded = isExpandedLayout()
    val scaffoldDirective = defaultDirective.copy(
        maxHorizontalPartitions = if (isExpanded) 2 else 1,
        horizontalPartitionSpacerSize = 0.dp, // Remove the white border
        defaultPanePreferredWidth = 360.dp, // Slightly wider default for chat list
    )
    val detail = chatDetail(uiState.selectedConversationId, uiState.activeConversations)
    val scaffoldValue = chatScaffoldValue(isExpanded, detail)
    val searching = isSearchingConversations(uiState, conversationSearchTextFieldState)
    val newUser = uiState.ownerSession?.takeIf { uiState.welcomesNewUser && !searching && !uiState.showArchived }
    val copyIdentity = rememberCopyToClipboard(snackbarHostState)
    // Anchors are the only bound the scaffold offers: a drag can overshoot but settles to the
    // nearest one, so the ladder's ends are what actually clamp the list pane. Kept remembered
    // because rememberPaneExpansionState restarts its restore effect whenever the list changes.
    val paneAnchors = remember {
        (LIST_PANE_MIN_PERCENT..LIST_PANE_MAX_PERCENT).map {
            PaneExpansionAnchor.Proportion(it / 100f)
        }
    }
    val splitterInteractionSource = remember { MutableInteractionSource() }
    // The scaffold lets a drag run to the full layout and only bounds it on release, via anchors.
    // Measuring both edges lets consumeDragDelta stop the pane at the limits mid-drag instead.
    var scaffoldLeft by remember { mutableFloatStateOf(0f) }
    var scaffoldWidth by remember { mutableFloatStateOf(0f) }
    var splitterCenter by remember { mutableFloatStateOf(0f) }
    val conversationSearchFocusRequester = remember { FocusRequester() }

    val isListPaneHidden =
        scaffoldValue[ListDetailPaneScaffoldRole.List] == PaneAdaptedValue.Hidden
    val isComposerVisible = detail is ChatDetail.Open
    val lastOpenDetail = remember { LastOpenDetail() }

    // Record what the user last saw at the top, so the return can tell whether the list reordered
    // while they were gone. ON_STOP runs inside the lifecycle callback; a coroutine would not be
    // guaranteed to run before the OS kills a backgrounded process.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!isListPaneHidden) onUiAction(ConversationListUiAction.SnapshotListTop)
    }
    var listPaneWasVisible by remember { mutableStateOf(!isListPaneHidden) }
    LaunchedEffect(isListPaneHidden) {
        if (listPaneWasVisible && isListPaneHidden) {
            onUiAction(ConversationListUiAction.SnapshotListTop)
        }
        listPaneWasVisible = !isListPaneHidden
    }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(isComposerVisible) {
        onComposerVisibilityChanged(isComposerVisible)
        // The closed chat stays composed while its pane slides out, so its composer's own
        // dispose-time keyboard hide would land only after the slide.
        if (!isComposerVisible) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    val launchers = rememberAttachmentLaunchers(
        (detail as? ChatDetail.Open)?.conversation?.conversation?.id ?: NO_CONVERSATION,
        onUiAction,
    )
    val hoistedOverlay: FullScreenOverlay? =
        messagesUiState.hoistedMediaViewer(isExpanded) ?: messagesUiState.hoistedAttachmentEditor(isExpanded)
    DisposableEffect(Unit) {
        onDispose {
            onComposerVisibilityChanged(false)
        }
    }

    // What the value overload of ListDetailPaneScaffold does internally, held here so the back
    // gesture can seek the list/detail transition.
    val scaffoldState = remember { MutableThreePaneScaffoldState(scaffoldValue) }
    LaunchedEffect(scaffoldValue) { scaffoldState.animateTo(scaffoldValue) }

    val hasOverlay = messagesUiState.fullScreenOverlay != null
    ScreenBackHandler(detail is ChatDetail.Open && hasOverlay) {
        onUiAction(ConversationListUiAction.CloseFullScreenOverlay)
    }
    @Suppress("DEPRECATION") PredictiveBackHandler(detail is ChatDetail.Open && !hasOverlay && !isExpanded) { progress ->
        val listValue = chatScaffoldValue(isExpanded = false, detail = ChatDetail.None)
        try {
            progress.collect { scaffoldState.seekTo(it.progress, listValue) }
            onUiAction(ConversationListUiAction.ClearSelection)
        } catch (e: CancellationException) {
            // A cancelled gesture leaves the value unchanged, so nothing else animates it back.
            withContext(NonCancellable) { scaffoldState.animateTo(scaffoldState.currentState) }
            throw e
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        SnackbarAboveInput(snackbarHostState) {
            ListDetailPaneScaffold(
                modifier = Modifier.fillMaxSize().onGloballyPositioned {
                    scaffoldLeft = it.positionInRoot().x
                    scaffoldWidth = it.size.width.toFloat()
                }.onPreviewKeyEvent { keyEvent ->
                    if (usesPointerUx() &&
                        keyEvent.type == KeyEventType.KeyDown &&
                        keyEvent.key == Key.F &&
                        (keyEvent.isCtrlPressed || keyEvent.isMetaPressed)
                    ) {
                        // The field is absent in the archived and icon-only list modes.
                        runCatching { conversationSearchFocusRequester.requestFocus() }
                        true
                    } else {
                        false
                    }
                },
                directive = scaffoldDirective,
                scaffoldState = scaffoldState,
                listPane = {
                    AnimatedPane(modifier = Modifier) {
                        val pane = newConversationPane
                        if (showNewConversationPane && pane != null) {
                            Box(modifier = Modifier.fillMaxSize().paneTrailingEdge()) {
                                pane(onNewConversationPaneDismissed) { conversationId ->
                                    onNewConversationPaneDismissed()
                                    onUiAction(
                                        ConversationListUiAction.ConversationClicked(
                                            conversationId,
                                            null,
                                        )
                                    )
                                }
                            }
                            return@AnimatedPane
                        }
                        ConversationListPane(
                            uiState = uiState,
                            searchTextState = conversationSearchTextFieldState,
                            searchFocusRequester = conversationSearchFocusRequester,
                            archivedUiState = archivedConversationsUiState,
                            listPaneVisible = !isListPaneHidden,
                            newUserWelcome = newUser?.takeIf { !isExpanded }?.let { owner ->
                                {
                                    NewUserWelcome(
                                        owner = owner,
                                        onCopyIdentity = copyIdentity,
                                        onInvite = onInviteFriend,
                                        onAddContact = onAddContact,
                                    )
                                }
                            },
                            onProfileClick = onNavigateToSettingsScreen,
                            onUiAction = onUiAction,
                        )
                    }
                },
                detailPane = {
                    AnimatedPane {
                        if (detail is ChatDetail.Open) {
                            lastOpenDetail.detail = detail
                            lastOpenDetail.messages = messagesUiState
                        }
                        // On a compact window closing a chat hides this pane, which slides out with
                        // whatever it renders: keep drawing the chat, not the empty placeholder.
                        val closing = !isExpanded && detail !is ChatDetail.Open
                        val shown = if (closing) lastOpenDetail.detail else detail
                        if (shown is ChatDetail.Open) {
                            key(shown.conversation.conversation.id) {
                                ConversationMessagesPane(
                                    conversation = shown.conversation,
                                    uiState = if (closing) lastOpenDetail.messages else messagesUiState,
                                    textFieldState = messageInputTextFieldState,
                                    searchTextState = messagesSearchTextState,
                                    showBackButton = isListPaneHidden,
                                    onBackClick = {
                                        if (!closing) onUiAction(ConversationListUiAction.ClearSelection)
                                    },
                                    onUiAction = if (closing) ({}) else onUiAction,
                                    launchers = launchers,
                                    hoistMediaViewer = isExpanded,
                                    hoistAttachmentEditor = isExpanded,
                                    vaultActive = uiState.vaultActive,
                                )
                            }
                        } else if (newUser != null) {
                            NewUserWelcomePane(
                                owner = newUser,
                                onCopyIdentity = copyIdentity,
                                onInvite = onInviteFriend,
                                onAddContact = onAddContact,
                            )
                        } else {
                            EmptyDetailPane(
                                title = stringResource(
                                    MR.string.chat_select_a_conversation
                                ), subtitle = stringResource(
                                    MR.string.chat_select_a_conversation_hint
                                )
                            )
                        }
                    }
                },
                paneExpansionState = rememberPaneExpansionState(
                    keyProvider = scaffoldValue,
                    anchors = paneAnchors,
                    consumeDragDelta = { delta ->
                        if (scaffoldWidth <= 0f) delta else {
                            val offset = splitterCenter - scaffoldLeft
                            (offset + delta).coerceIn(
                                scaffoldWidth * LIST_PANE_MIN_PERCENT / 100f,
                                scaffoldWidth * LIST_PANE_MAX_PERCENT / 100f,
                            ) - offset
                        }
                    },
                ),
                // M3's VerticalDragHandle animates itself off the hover interaction, which on Skiko
                // never goes quiet: it pinned the desktop render loop at ~164 fps and ~15% GPU while
                // idle. This handle is an invisible hit strip over the hairline ConversationListPane
                // already draws, with nothing to animate.
                paneExpansionDragHandle = if (!usesPointerUx()) null else {
                    { state ->
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .width(SPLITTER_HIT_WIDTH)
                                .onGloballyPositioned {
                                    splitterCenter = it.positionInRoot().x + it.size.width / 2f
                                }
                                .horizontalResizeCursor()
                                .paneExpansionDraggable(
                                    state = state,
                                    minTouchTargetSize = SPLITTER_HIT_WIDTH,
                                    interactionSource = splitterInteractionSource,
                                )
                        )
                    }
                },
                )

            // Inside SnackbarAboveInput, whose host draws after it, so snackbars still show above it. The bubble that opened it
            // belongs to the pane's SharedTransitionLayout, out of reach of this one, so what is
            // left here is a fade over the pane, which stays opaque under it.
            if (isExpanded) {
                SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = hoistedOverlay,
                        modifier = Modifier.fillMaxSize(),
                        contentKey = { overlay ->
                            when (overlay) {
                                null -> "none"
                                is FullScreenOverlay.ViewMessageData -> "view"
                                is FullScreenOverlay.VideoPlayerData -> "videoPlayer"
                                is FullScreenOverlay.FilePreviewData -> "pdf"
                                is FullScreenOverlay.ViewOnceViewer -> "viewOnce"
                                is FullScreenOverlay.AttachmentData -> "attachment"
                            }
                        },
                        transitionSpec = { viewerOverScreen(opening = targetState != null) },
                    ) { overlay ->
                        when (overlay) {
                            null -> Unit
                            is FullScreenOverlay.MediaViewer -> ChatMediaViewer(
                                data = overlay,
                                uiState = messagesUiState,
                                vaultActive = uiState.vaultActive,
                                onUiAction = onUiAction,
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this@AnimatedContent,
                            )
                            is FullScreenOverlay.AttachmentData -> ConversationAttachmentEditor(
                                data = overlay,
                                sendQuality = messagesUiState.sendQuality,
                                textFieldState = messageInputTextFieldState,
                                launchers = launchers,
                                revealed = transition.currentState == EnterExitState.Visible,
                                momentSendQuality = messagesUiState.momentSendQuality,
                                onUiAction = onUiAction,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview
@Composable
fun ConversationListUiPreview() {
    HomebaseTheme {
        ConversationListUi(
            snackbarHostState = SnackbarHostState(),
            uiState = ConversationListUiState(),
            messagesUiState = MessageListUiState(),
            archivedConversationsUiState = ArchivedConversationsUiState(),
            conversationSearchTextFieldState = TextFieldState(),
            messagesSearchTextState = TextFieldState(),
            messageInputTextFieldState = RichTextState(),
            onUiAction = {},
            onNavigateToSettingsScreen = {},
        )
    }
}
