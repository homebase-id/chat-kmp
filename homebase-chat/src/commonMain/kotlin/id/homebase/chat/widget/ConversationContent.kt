package id.homebase.chat.widget

import id.homebase.core.widget.rememberContactName
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.sp
import id.homebase.chat.services.sticker.StickerService
import id.homebase.chat.services.sticker.StickerStream
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.agentui.AgentUiTreeLoader
import id.homebase.chat.agentui.LocalAgentUiConversation
import id.homebase.chat.agentui.agentUiConversation
import id.homebase.chat.data.MessageUiModel
import id.homebase.core.widget.LocalSnackbarAboveInputHost
import id.homebase.core.widget.keepSnackbarsAbove
import kotlinx.collections.immutable.ImmutableList
import id.homebase.api.common.OdinId
import id.homebase.chat.contactcard.LocalContactCardSnackbar
import id.homebase.chat.contactcard.LocalSavedContactIdentities
import id.homebase.chat.conversationlist.ConversationListUiAction
import co.touchlab.kermit.Logger
import id.homebase.chat.dice.BattleRollSheet
import id.homebase.chat.dice.DiceRollComposerSheet
import id.homebase.chat.dice.DiceRollDescriptor
import id.homebase.chat.dice.computeBattleChainCap
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.event.EventComposerSheet
import id.homebase.chat.groodle.GroodleComposerSheet
import id.homebase.chat.poll.PollComposerSheet
import id.homebase.chat.event.EventDetailDialog
import id.homebase.chat.event.EventRsvp
import id.homebase.chat.services.renderer.PayloadRenderer
import id.homebase.chat.conversationlist.MessageClusterPosition
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.matching
import id.homebase.chat.conversationlist.MessageListUiSheet
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.PendingOutgoingMessage
import id.homebase.chat.conversationlist.clusterPendingInto
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.RecipientType
import id.homebase.chat.conversationlist.RecordingData
import id.homebase.chat.conversationlist.lastEditableMessage
import id.homebase.chat.conversationlist.messageListKey
import id.homebase.chat.conversationlist.resolveOwnSendFollowTarget
import id.homebase.chat.createconversation.ContactItem
import id.homebase.chat.createconversation.GroupOrConversationItem
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.convo.OneOnOneConnectionStatus
import id.homebase.chat.calling.CallActionButtons
import id.homebase.chat.calling.LocalCallStarter
import id.homebase.chat.calling.rememberCallStarter
import id.homebase.chat.moments.holds
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.ConversationAvatar
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.core.settings.rememberEnterSendsMessage
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.core.util.boundedFirstVisibleItemIndex
import id.homebase.core.util.dismissKeyboardOnTap
import id.homebase.core.util.usesComposerPopovers
import id.homebase.core.util.isMobile
import id.homebase.core.util.keyboardAsState
import id.homebase.core.util.keyboardPanelAnchoredList
import id.homebase.core.util.keyboardPanelSlot
import id.homebase.core.util.rememberKeyboardPanelState
import id.homebase.core.util.programmaticBackspace
import id.homebase.core.util.toMessageMarkdown
import id.homebase.core.widget.ReactionsBottomSheet
import id.homebase.core.widget.HomebaseVerticalScrollbar
import id.homebase.core.widget.MinimalSearchTextField
import id.homebase.core.widget.StyledSearchTextField
import id.homebase.common.widget.FileDropOverlay
import id.homebase.common.widget.FileDropPreview
import id.homebase.common.widget.FileDropWording
import id.homebase.common.widget.fileDropTarget
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.chat_drop_files_none_usable
import id.homebase.resources.chat_drop_files_subtitle
import id.homebase.resources.chat_drop_files_title
import id.homebase.resources.chat_drop_folders_title
import id.homebase.resources.chat_group_not_connected_disclaimer
import id.homebase.resources.chat_group_rejoin_accept
import id.homebase.resources.chat_group_rejoin_decline
import id.homebase.resources.chat_group_rejoin_pending_description
import id.homebase.resources.chat_group_you_left
import id.homebase.resources.chat_group_you_were_removed
import id.homebase.resources.chat_message_block
import id.homebase.resources.chat_message_block_confirm_body
import id.homebase.resources.chat_message_block_confirm_title
import id.homebase.resources.chat_message_forward_to
import id.homebase.resources.chat_pinned_icon
import id.homebase.resources.chat_pinned_messages_empty
import id.homebase.resources.chat_pinned_messages_title
import id.homebase.resources.chat_unpin_message
import id.homebase.resources.chat_message_search_no_results
import id.homebase.resources.chat_message_search_result_count
import id.homebase.resources.chat_next_result
import id.homebase.resources.chat_load_older_messages
import id.homebase.resources.chat_no_messages
import id.homebase.resources.chat_not_connected_description
import id.homebase.resources.chat_not_connected_incoming_description
import id.homebase.resources.chat_not_connected_outgoing_description
import id.homebase.resources.chat_not_connected_review_request
import id.homebase.resources.chat_not_connected_send_request
import id.homebase.resources.chat_not_connected_view_request
import id.homebase.resources.chat_note_to_self
import id.homebase.resources.chat_options
import id.homebase.resources.chat_previous_result
import id.homebase.resources.chat_jump_to_mention
import id.homebase.resources.chat_scroll_to_bottom
import id.homebase.resources.chat_search_placeholder
import id.homebase.resources.chat_send_message_button
import id.homebase.resources.connect
import id.homebase.resources.contacts
import id.homebase.resources.groups
import id.homebase.resources.menu_back
import id.homebase.resources.recents
import id.homebase.resources.search
import id.homebase.resources.time_today
import id.homebase.resources.time_yesterday
import id.homebase.resources.you
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.char
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import id.homebase.core.widget.HoverTooltip

/** Upper bound on waiting for an own send to appear in the list before the
 *  follow token is consumed unscrolled (the send failed or was gated out). */
private const val OWN_SEND_FOLLOW_TIMEOUT_MS = 5_000L

private enum class ComposerPanel { Emoji, Attachments }

private const val SCROLL_TO_NEWEST_ATTEMPTS = 4

// Mirrors the states in which the composer below is replaced by a banner — keep the two in sync,
// or a dropped file lands in a conversation with nothing to send it from.
private fun EnrichedConversationUiModel.acceptsAttachments(): Boolean =
    conversation.conversationState != ConversationState.Left &&
        conversation.conversationState != ConversationState.Removed &&
        conversation.conversationState != ConversationState.RejoinPending &&
        oneOnOneConnectionStatus !is OneOnOneConnectionStatus.NotConnected &&
        oneOnOneConnectionStatus !is OneOnOneConnectionStatus.OutgoingRequestPending &&
        oneOnOneConnectionStatus !is OneOnOneConnectionStatus.IncomingRequestPending

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ConversationContent(
    conversation: EnrichedConversationUiModel,
    uiState: MessageListUiState,
    textFieldState: RichTextState,
    searchTextState: TextFieldState,
    recordingData: RecordingData?,
    listState: LazyListState,
    showBackButton: Boolean,
    onBackClick: () -> Unit,
    onUiAction: (ConversationListUiAction) -> Unit,
    // The camera is hosted by the pane: this content leaves composition once the editor it hands off to opens.
    onCameraClick: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val stickerStream = koinInject<StickerStream>()
    val savedStickers by stickerStream.stickers.collectAsStateWithLifecycle()
    val savedStickerSourceIds = remember(savedStickers) { savedStickers.mapNotNullTo(HashSet()) { it.sourceFileId } }
    val focusRequester = remember { FocusRequester() }
    val focusRequesterSearch = remember { FocusRequester() }
    val enterSendsMessage = rememberEnterSendsMessage()
    val focusManager = LocalFocusManager.current
    val bottomPanel = rememberKeyboardPanelState()
    var panelContent by remember { mutableStateOf(ComposerPanel.Emoji) }
    var showEventComposer by remember { mutableStateOf(false) }
    var showGroodleComposer by remember { mutableStateOf(false) }
    var showDiceRollComposer by remember { mutableStateOf(false) }
    var showPollComposer by remember { mutableStateOf(false) }
    val composerPopovers = usesComposerPopovers()
    var showConversationMenu by remember { mutableStateOf(false) }
    var showBlockConfirmDialog by remember { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val isKeyboardVisible by keyboardAsState()
    var wasKeyboardVisible by remember { mutableStateOf(isKeyboardVisible) }
    val coroutineScope = rememberCoroutineScope()
    var showScrollToBottom by remember { mutableStateOf(false) }
    var showFloatingDate by remember { mutableStateOf(false) }

    // Hoisted composer staging slot. Owned at this level so user-initiated attachments
    // (location, contact, etc.) can be appended from outside the input bar (e.g. from the
    // attachment sheet). Auto-detected attachments (link previews from typed URLs) write here
    // too, via `MessageInputBar`'s onPayloadRenderersChange callback.
    var payloadRenderers by remember { mutableStateOf<List<PayloadRenderer>>(emptyList()) }

    val sharedSnackbarHost = LocalSnackbarAboveInputHost.current
    val snackbarHostState = sharedSnackbarHost ?: remember { SnackbarHostState() }
    val copyToClipboard = rememberCopyToClipboard(snackbarHostState)

    var dropPreview by remember { mutableStateOf<FileDropPreview?>(null) }
    val foldersOnlyDropMessage = stringResource(MR.string.chat_drop_files_none_usable)

    LaunchedEffect(uiState.isSearchActive) {
        if (uiState.isSearchActive) {
            focusRequesterSearch.requestFocus()
        }
    }

    LaunchedEffect(uiState.replyToMessage) {
        if (uiState.replyToMessage != null) {
            withFrameNanos {}
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(uiState.currentSearchResultIndex, uiState.searchResultMessageIds) {
        val focusedId = uiState.searchResultMessageIds.getOrNull(uiState.currentSearchResultIndex)
            ?: return@LaunchedEffect
        val idx = uiState.messages.indexOfFirst {
            it is MessageListContentModel.Message && it.message.id == focusedId
        }
        if (idx >= 0) {
            listState.animateScrollToItem(idx)
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val totalItems = listState.layoutInfo.totalItemsCount
            if (totalItems == 0) return@snapshotFlow false
            val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                ?: return@snapshotFlow false
            lastVisibleIndex < totalItems - 1
        }.collect { showScrollToBottom = it }
    }

    val pendingMention = uiState.nextMention?.messageId
    LaunchedEffect(listState, pendingMention) {
        if (pendingMention == null) return@LaunchedEffect
        val key = pendingMention.toString()
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
        onUiAction(ConversationListUiAction.MentionSeen(pendingMention))
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collectLatest { scrolling ->
                if (scrolling) {
                    showFloatingDate = true
                } else {
                    delay(400L)
                    showFloatingDate = false
                }
            }
    }

    // Auto-follow: when the list grows, scroll to the new last item if EITHER
    //  - the user was already at the bottom (a new incoming/sent message while
    //    reading the latest), OR
    //  - the growth is the user's OWN just-sent message — so typing while
    //    scrolled up moves you down to your message (Signal/WhatsApp behaviour).
    // Someone else's message arriving while you're scrolled up is left alone.
    //
    // When `hasNewerMessages == true` the user is paged backwards into history
    // (or the window was trimmed past MAX_WINDOW_SIZE): the bottom of the loaded
    // window is NOT the latest message, and ChatMessageStream gates incoming-stream
    // upserts (including the user's own optimistic send) on the same flag — so the
    // list can only grow via prepend here and must never auto-follow. The own-send
    // case in that state is handled separately by a reload (jumpToLatestAfterOwnSend
    // in the ViewModel), which resets hasNewerMessages and lands on the sent message.
    val hasNewerForAutoFollow = rememberUpdatedState(uiState.hasNewerMessages)
    val myOdinId = uiState.ownerSession?.odinId
    // Identity + authorship of the BOTTOM of the merged list: a trailing pending
    // outgoing placeholder (file/video send, shown before the real bubble lands)
    // or the last loaded message. The own-send arm below fires only when this
    // KEY changes to one of the user's own items — so a genuine new send at the
    // bottom follows, while an older-message prepend (which also grows the list
    // but leaves the bottom key unchanged) does NOT yank the user back down.
    val bottomItem = rememberUpdatedState(run {
        val convoId = conversation.conversation.id
        val lastMsg = (uiState.messages.lastOrNull { it is MessageListContentModel.Message }
            as? MessageListContentModel.Message)?.message
        val trailingPending = uiState.pendingOutgoing
            .filter { it.conversationId == convoId }
            .maxByOrNull { it.sentAt }
        when {
            // Pending placeholders sort to the bottom only when newer than the
            // last loaded message (mirrors the mergedItems interleave). They are
            // always the user's own outgoing content.
            trailingPending != null &&
                (lastMsg == null || trailingPending.sentAt > lastMsg.userDate) ->
                trailingPending.id to true
            lastMsg != null ->
                lastMsg.id to (myOdinId != null && lastMsg.sender == myOdinId)
            else -> null to false
        }
    })
    AutoFollowNewItems(listState, conversation.conversation.id, bottomItem, hasNewerForAutoFollow)
    KeepListEndInView(listState, conversation.conversation.id)

    // One-time own-send follow: every send arm sets scrollToLatestRequest so the
    // user's own message always lands visible, even when scrolled up into history
    // (#995). Attachment sends put a placeholder in the list in the same update
    // that arms the token (and remount this composable, which is why the
    // layout-growth auto-follow above can't cover them — it restarts with
    // previousTotal = 0). Text/reply/location sends have NO placeholder — the
    // message reaches uiState.messages asynchronously via the optimistic-write
    // round-trip — so wait until the requested id is actually in the merged data
    // AND laid out before following; scrolling earlier targets the previous last
    // item. Skipped (but still consumed) when paged into history —
    // jumpToLatestAfterOwnSend handles that case with a ScrollToLatest reload
    // once the send completes.
    val messagesForOwnSend = rememberUpdatedState(uiState.messages)
    val pendingForOwnSend = rememberUpdatedState(uiState.pendingOutgoing)
    LaunchedEffect(uiState.scrollToLatestRequest) {
        val requestedId = uiState.scrollToLatestRequest ?: return@LaunchedEffect
        if (!uiState.hasNewerMessages) {
            // Bounded so a failed send (whose message never arrives) can't pin
            // the token armed forever; consume runs either way.
            withTimeoutOrNull(OWN_SEND_FOLLOW_TIMEOUT_MS) {
                val target = snapshotFlow {
                    resolveOwnSendFollowTarget(
                        requestedId = requestedId,
                        messages = messagesForOwnSend.value,
                        pendingOutgoing = pendingForOwnSend.value,
                        conversationId = conversation.conversation.id,
                        laidOutItemCount = listState.layoutInfo.totalItemsCount - 1, // without listEnd
                    ) ?: -1
                }.first { it > 0 }
                listState.animateScrollToItemUnlessPreempted(target) // listEnd's index
            }
        }
        onUiAction(ConversationListUiAction.ConsumeScrollToLatestRequest)
    }

    // On iOS, UITextView can auto-become first responder during initial
    // composition, briefly flashing the keyboard and shifting the layout.
    // Block focus until the first frame has been laid out.  On Android/Desktop
    // the flag starts true so behaviour is unchanged.
    val needsFocusGuard = isMobile()
    var inputFocusable by remember(conversation.conversation.id) {
        mutableStateOf(!needsFocusGuard)
    }

    if (needsFocusGuard) {
        LaunchedEffect(conversation.conversation.id) {
            // One frame is enough for Compose to finish layout; 150 ms covers
            // the iOS first-responder race without a noticeable typing delay.
            kotlinx.coroutines.delay(150)
            inputFocusable = true
        }
    }

    DisposableEffect(conversation.conversation.id) {
        focusManager.clearFocus()

        // No clearFocus here: by dispose, focus may already belong to what replaced this, like the media viewer.
        onDispose { keyboardController?.hide() }
    }

    // Build a lookup map of reply target ID -> MessageUiModel for reply image thumbnails.
    // Only includes messages that are actually referenced by a reply, to avoid O(n) map of all messages.
    val replyMessages = remember(uiState.messages) {
        val allMessages = uiState.messages.filterIsInstance<MessageListContentModel.Message>()
        val replyTargetIds = allMessages.mapNotNullTo(mutableSetOf()) {
            it.message.messageAppData.replyPreview?.replyUniqueId
        }
        if (replyTargetIds.isEmpty()) {
            persistentMapOf()
        } else {
            allMessages.filter { it.message.id in replyTargetIds }
                .associate { it.message.id to it.message }
                .toPersistentMap()
        }
    }

    // Agent cards and the action replies that answer them, folded or not: each card marks and shows what was chosen.
    val ownDomain = uiState.ownerSession?.odinId?.domainName
    val agentUiLoader = koinInject<AgentUiTreeLoader>()
    val agentUiConversation = remember(uiState.messages, uiState.agentUiReplies, ownDomain, agentUiLoader) {
        val shown = uiState.messages.mapNotNull { (it as? MessageListContentModel.Message)?.message }
        agentUiConversation(shown + uiState.agentUiReplies, agentUiLoader::cached) {
            ownDomain != null && it.originalAuthor?.domainName == ownDomain
        }
    }

    // All valid dice-roll descriptors in the loaded conversation slice. Used by
    // dice-roll bubbles to render battle-leader lines and by the long-press menu
    // to gate the Battle entry on chain cap / no-rebattle. One filter per
    // message-list change, then read-only downstream.
    val allDiceDescriptors = remember(uiState.messages) {
        uiState.messages.asSequence()
            .filterIsInstance<MessageListContentModel.Message>()
            .mapNotNull { (it.message.messageContent as? MessageContent.DiceRoll)?.descriptor }
            .filter { it.isValid() }
            .toList()
            .toPersistentList()
    }

    // Maximum number of rolls a battle chain can hold in this conversation:
    // capped by the protocol's MAX_BATTLE_PARTICIPANTS, but for chats with
    // fewer members the cap is the roster itself. `participants` already
    // includes self (per ConversationService.kt:222), so it is the roster.
    // When this number is reached the bubble switches from "leads" to "won"
    // (the chain can no longer be overtaken).
    val chainCap = remember(conversation.conversation.participants.size) {
        computeBattleChainCap(conversation.conversation.participants.size)
    }

    // Save the draft whenever this thread stops — navigating away, or the app going
    // to background (where the OS may kill the process without warning). Makes the
    // periodic save the only thing the draft actually depends on: nothing here has
    // to fire for the draft to survive, it just narrows the window (#1122).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        onUiAction(ConversationListUiAction.FlushDraft)
    }

    @Suppress("DEPRECATION") BackHandler(uiState.isSearchActive || bottomPanel.isOpen || isKeyboardVisible || uiState.isEditingMessageId != null) {
        if (uiState.isSearchActive) {
            onUiAction(ConversationListUiAction.SearchMessagesBackClicked)
            searchTextState.clearText()
            return@BackHandler
        }
        bottomPanel.close()
        keyboardController?.hide()
        // Only a back that's actually cancelling an in-progress edit should reset
        // the composer — CancelEditMessage clears it. A back that's merely
        // dismissing the keyboard must leave the typed text (and its draft) intact
        // (#1122; previously it wiped whatever you were composing).
        if (uiState.isEditingMessageId != null) {
            onUiAction(ConversationListUiAction.CancelEditMessage)
        }
    }

    val fileLauncher = rememberFilePickerLauncher { file ->
        file?.let {
            onUiAction(
                ConversationListUiAction.AttachPlatformFile(
                    conversationId = conversation.conversation.id,
                    files = listOf(file),
                )
            )
        }
    }
    val galleryLauncher = rememberFilePickerLauncher(
        type = FileKitType.ImageAndVideo,
        mode = FileKitMode.Multiple(),
    ) { files ->
        files?.takeIf { it.isNotEmpty() }?.let {
            onUiAction(
                ConversationListUiAction.AttachPlatformFile(
                    conversationId = conversation.conversation.id,
                    files = it,
                    isImage = true,
                )
            )
        }
    }
    val attachmentActions = attachmentActions(
        onGalleryClick = { galleryLauncher.launch() },
        onFileClick = { fileLauncher.launch() },
        onContactClick = {
            onUiAction(ConversationListUiAction.OpenShareContact(conversation.conversation.id))
        },
        onLocationClick = {
            Logger.d(tag = "LocationShare") { "share location clicked" }
            onUiAction(ConversationListUiAction.OpenShareLocation(conversation.conversation.id))
        },
        onEventClick = { showEventComposer = true },
        onGroodleClick = { showGroodleComposer = true },
        onDicesClick = { showDiceRollComposer = true },
        onPollClick = { showPollComposer = true },
    )
    val popoverAttachmentActions = if (composerPopovers) attachmentActions else null

    ConversationContentSheets(
        uiState = uiState,
        onUiAction = onUiAction,
    )

    // Host-level event detail opened via a reply-preview tap. The per-bubble
    // EventBubble manages its own dialog for direct taps; this one covers the
    // case where the original Event is the *target* of a reply (and may be
    // outside the loaded message window — handler resolves via DB on miss).
    uiState.replyTargetEventDetail?.let { detail ->
        EventDetailDialog(
            descriptor = detail.descriptor,
            messageId = detail.messageId,
            conversationId = detail.conversationId,
            ownReactions = detail.ownReactions,
            counts = remember(detail.reactionSummary) { EventRsvp.counts(detail.reactionSummary) },
            onDismiss = { onUiAction(ConversationListUiAction.DismissEventDetailFromReply) },
            organizer = detail.organizer,
        )
    }

    uiState.messageReactions?.let { reactions ->
        ReactionsBottomSheet(
            reactions = reactions,
            isLoading = uiState.isReactionsLoading,
            ownerOdinId = uiState.ownerSession?.odinId?.domainName,
            onContactClick = { odinId ->
                onUiAction(ConversationListUiAction.ShowContactInfo(odinId))
            },
            onAddReaction = uiState.reactionDetailsMessageId?.let { messageId ->
                { emoji: String ->
                    onUiAction(
                        ConversationListUiAction.ToggleReaction(
                            conversationId = conversation.conversation.id,
                            messageId = messageId,
                            reaction = emoji,
                        )
                    )
                }
            },
            onDismiss = { onUiAction(ConversationListUiAction.HideReactionDetails) },
        )
    }

    // Sticker-tap bottom sheet (WhatsApp-style): tapping a sticker message opens this instead
    // of the fullscreen viewer. Add/Remove from the user's library + Save to device. Each row
    // dispatches then dismisses; the sheet state is cleared on dismiss.
    uiState.stickerOptionsSheet?.let { sheet ->
        val stickerService = koinInject<StickerService>()
        StickerOptionsSheet(
            stickerImage = sheet.stickerImage,
            isAlreadySaved = sheet.sourceFileId in savedStickerSourceIds,
            librarySync = stickerStream.firstSync.collectAsStateWithLifecycle().value,
            onRetryLibrary = stickerService::syncAgain,
            onAddToLibrary = {
                onUiAction(
                    ConversationListUiAction.SaveStickerFromMessage(sheet.messageId, sheet.payloadKey)
                )
                onUiAction(ConversationListUiAction.DismissStickerOptions)
            },
            onRemoveFromLibrary = {
                onUiAction(
                    ConversationListUiAction.RemoveStickerFromMessage(sheet.sourceFileId)
                )
                onUiAction(ConversationListUiAction.DismissStickerOptions)
            },
            onSaveToDevice = {
                // The same save as the full-screen viewer's: saveReceived, then FileSaved or OfferRefusedSave.
                onUiAction(
                    ConversationListUiAction.DownloadMedia(sheet.messageId, sheet.payloadKey)
                )
                onUiAction(ConversationListUiAction.DismissStickerOptions)
            },
            onDismiss = { onUiAction(ConversationListUiAction.DismissStickerOptions) },
        )
    }

    uiState.pendingGifPaste?.let { paste ->
        GifPasteSheet(
            bytes = paste.bytes,
            onSendAsSticker = { onUiAction(ConversationListUiAction.SendPastedGifAsSticker) },
            onSendAsGif = { onUiAction(ConversationListUiAction.SendPastedGifAsGif) },
            onDismiss = { onUiAction(ConversationListUiAction.DismissPastedGif) },
        )
    }

    if (showBlockConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showBlockConfirmDialog = false },
            title = { Text(stringResource(MR.string.chat_message_block_confirm_title)) },
            text = { Text(stringResource(MR.string.chat_message_block_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showBlockConfirmDialog = false
                    conversation.conversation.participants.firstOrNull()?.let { participant ->
                        onUiAction(ConversationListUiAction.BlockUser(participant))
                    }
                }) {
                    Text(stringResource(MR.string.chat_message_block))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBlockConfirmDialog = false }) {
                    Text(stringResource(MR.string.cancel))
                }
            }
        )
    }

    val callStarter = rememberCallStarter(conversation)
    CompositionLocalProvider(
        LocalCallStarter provides callStarter,
        LocalCurrentOdinId provides (uiState.ownerSession?.odinId?.domainName ?: ""),
        LocalMentionNames provides uiState.mentionNames,
        LocalUploadConnected provides uiState.isConnected,
        LocalSavedContactIdentities provides uiState.savedContactIdentities,
        LocalContactCardSnackbar provides snackbarHostState,
    ) {
    Scaffold(
        modifier = Modifier.fileDropTarget(
            enabled = conversation.acceptsAttachments() && !uiState.isSearchActive,
            onDragPreviewChanged = { dropPreview = it },
            onFilesDropped = { files ->
                if (files.isEmpty()) {
                    coroutineScope.launch { snackbarHostState.showSnackbar(foldersOnlyDropMessage) }
                } else {
                    onUiAction(
                        ConversationListUiAction.AttachPlatformFile(
                            conversationId = conversation.conversation.id,
                            files = files,
                        )
                    )
                }
            },
        ),
        topBar = {
            TopAppBar(
                title = {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        AnimatedVisibility(
                            visible = !uiState.isSearchActive,
                            enter = fadeIn(animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()),
                            exit = fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    onUiAction(
                                        ConversationListUiAction.ShowConversationSettings(
                                            conversation.conversation
                                        )
                                    )
                                }
                            ) {
                                Spacer(modifier = Modifier.width(8.dp))
                                ConversationAvatar(
                                    modifier = Modifier.focusable(), // to avoid textfield focus
                                    avatarModel = conversation.conversation.avatarModel,
                                    options = AvatarOptions(size = 36.dp, fontSize = 14.sp)
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                Column(modifier = Modifier.weight(1f, fill = false)) {
                                    val conversationTitle =
                                        if (conversation.conversation.isWithSelf)
                                            stringResource(MR.string.chat_note_to_self)
                                        else conversation.getDisplayName(
                                            youLabel = stringResource(MR.string.you),
                                        )
                                    Text(
                                        text = conversationTitle.withEmojiFont(),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxWidth()
                                .padding(end = 16.dp),
                            visible = uiState.isSearchActive,
                            enter = fadeIn(animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()) +
                                expandHorizontally(
                                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                    expandFrom = Alignment.End,
                                ),
                            exit = fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                                shrinkHorizontally(
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    shrinkTowards = Alignment.End,
                                )
                        ) {
                            MinimalSearchTextField(
                                textFieldState = searchTextState,
                                modifier = Modifier.fillMaxWidth()
                                    .focusRequester(focusRequesterSearch),
                                placeHolderText = stringResource(
                                    MR.string.chat_search_placeholder
                                ),
                                showBackButton = true,
                                onBackButtonClick = {
                                    onUiAction(
                                        ConversationListUiAction.SearchMessagesBackClicked
                                    )
                                    searchTextState.clearText()
                                })
                        }
                    }
                },
                navigationIcon = {
                    if (showBackButton && !uiState.isSearchActive) {
                        val back = stringResource(MR.string.menu_back)
                        HoverTooltip(back) {
                            IconButton(onClick = onBackClick) {
                                Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back)
                            }
                        }
                    }
                },
                actions = {
                    if (!uiState.isSearchActive) {
                        // One pin, either direction (#1012): my outgoing share OR someone sharing
                        // with me here. Tapping opens the live map (shows my dot + every sharer).
                        LiveShareIndicator(
                            untilMs = uiState.liveSharePinInConversationUntilMs,
                            onClick = {
                                onUiAction(ConversationListUiAction.OpenLiveLocationMap)
                            },
                        )
                        CallActionButtons(callStarter)
                        uiState.unseenMoments?.takeIf { it.unseenCount > 0 }?.let { moments ->
                            MomentsButton(moments.unseenCount) { onUiAction(ConversationListUiAction.OpenMoment(listOf(moments.openAt))) }
                        }
                        val options = stringResource(MR.string.chat_options)
                        HoverTooltip(options) {
                            IconButton(onClick = { showConversationMenu = true }) {
                                Icon(imageVector = Icons.Default.MoreVert, contentDescription = options)
                            }
                        }
                        ConversationMenu(
                            showMenu = showConversationMenu,
                            dismissMenu = { showConversationMenu = false },
                            isGroup = conversation.conversation.isGroupConversation,
                            isArchived = conversation.conversation.conversationState == ConversationState.Archived,
                            isPinned = conversation.conversation.isPinned,
                            onConversationInfo = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.ShowConversationSettings(
                                        conversation.conversation
                                    )
                                )
                            },
                            onSearch = {
                                showConversationMenu = false
                                onUiAction(ConversationListUiAction.SearchMessagesClicked)
                            },
                            onMoments = {
                                showConversationMenu = false
                                onUiAction(ConversationListUiAction.OpenMoment(emptyList()))
                            },
                            onDelete = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.DeleteConversation(
                                        conversation.conversation.id
                                    )
                                )
                            },
                            onTogglePin = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.TogglePinConversation(
                                        conversation.conversation.id
                                    )
                                )
                            },
                            onArchive = {
                                showConversationMenu = false
                                if (conversation.conversation.conversationState == ConversationState.Archived) {
                                    onUiAction(
                                        ConversationListUiAction.UnarchiveConversation(
                                            conversation.conversation.id
                                        )
                                    )
                                } else {
                                    onUiAction(
                                        ConversationListUiAction.ArchiveConversation(
                                            conversation.conversation.id
                                        )
                                    )
                                }
                            },
                            onClear = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.ClearConversation(
                                        conversation.conversation.id
                                    )
                                )
                            },
                            onIntroduceEveryone = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.IntroduceEveryone(
                                        conversation.conversation.id
                                    )
                                )
                            },
                            onMarkAsRead = {
                                showConversationMenu = false
                                onUiAction(
                                    ConversationListUiAction.MarkAsRead(
                                        conversation.conversation.id,
                                        messages = null,
                                    )
                                )
                            },
                            onBlock = if (!conversation.conversation.isGroupConversation && !conversation.conversation.isWithSelf) {
                                {
                                    showConversationMenu = false
                                    showBlockConfirmDialog = true
                                }
                            } else null,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .clipToBounds()
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                PinnedMessagesBar(
                    pinnedMessages = uiState.pinnedMessages,
                    currentPinIndex = uiState.currentPinIndex,
                    onUiAction = onUiAction,
                )

                JumpTargetWaitingBar(isWaiting = uiState.awaitingJumpMessageId != null)

                AnimatedVisibility(
                    visible = conversation.conversation.isGroupConversation && conversation.missingConnections.isNotEmpty(),
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(16.dp)
                    ) {
                        Text(
                            stringResource(MR.string.chat_group_not_connected_disclaimer),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        ElevatedButton(
                            onClick = {
                                onUiAction(ConversationListUiAction.ConnectIdentities(conversation.missingConnections))
                            }) {
                            Text(stringResource(MR.string.connect))
                        }
                    }
                }

                val realMessageIds = remember(uiState.messages) {
                    uiState.messages
                        .filterIsInstance<MessageListContentModel.Message>()
                        .mapTo(HashSet()) { it.message.id }
                }
                val pendingForConvo = remember(
                    uiState.pendingOutgoing,
                    realMessageIds,
                    conversation.conversation.id
                ) {
                    uiState.pendingOutgoing.filter {
                        it.conversationId == conversation.conversation.id &&
                                it.id !in realMessageIds
                    }
                }
                // Merge pending placeholders into the messages list at the right
                // chronological position (sorted by sentAt vs. message.userDate).
                // This matters when a video is still processing — any text or
                // incoming messages with a later timestamp must render BELOW the
                // video placeholder, not above it.
                val mergedItems = remember(uiState.messages, pendingForConvo, myOdinId) {
                    if (pendingForConvo.isEmpty()) {
                        uiState.messages.toList<Any>()
                    } else {
                        val pending = pendingForConvo.sortedBy { it.sentAt }.toMutableList()
                        val result = mutableListOf<Any>()
                        for (item in uiState.messages) {
                            if (item is MessageListContentModel.Message) {
                                while (pending.isNotEmpty() &&
                                    pending.first().sentAt <= item.message.userDate
                                ) {
                                    result += pending.removeAt(0)
                                }
                            }
                            result += item
                        }
                        result.addAll(pending)
                        clusterPendingInto(result, myOdinId)
                    }
                }

                // Prepend compensation (#1223): when an older page lands while the viewport
                // is parked on a top marker row, key-based anchoring can't hold a message
                // steady — the "Load more" pill's key vanishes and the spinner row sits
                // ABOVE the insertion point — so the viewport teleports to the top of the
                // prepended block and the proximity trigger chain-loads from there. Pin the
                // first visible message row at its previous pixel offset instead; only
                // Message/pending rows are stable anchors (a date Section moves up when
                // older same-day messages land above it). requestScrollToItem applies at
                // the next measure, so there is no intermediate frame.
                var prevMergedItems by remember(conversation.conversation.id) {
                    mutableStateOf(mergedItems)
                }
                SideEffect {
                    if (prevMergedItems === mergedItems) return@SideEffect
                    prevMergedItems = mergedItems
                    val visible = listState.layoutInfo.visibleItemsInfo
                    val firstKey = visible.firstOrNull()?.key
                    if (firstKey != MessageListContentModel.LoadServerHistory.id &&
                        firstKey != MessageListContentModel.LoadingOlder.id
                    ) return@SideEffect
                    val indexByKey = HashMap<String, Int>(mergedItems.size)
                    mergedItems.forEachIndexed { i, item ->
                        if (item is MessageListContentModel.Message || item is PendingOutgoingMessage) {
                            indexByKey[messageListKey(item)] = i
                        }
                    }
                    val anchor = visible.firstOrNull {
                        (it.key as? String)?.let(indexByKey::containsKey) == true
                    } ?: return@SideEffect
                    val newIndex = indexByKey.getValue(anchor.key as String)
                    if (newIndex > anchor.index) {
                        listState.requestScrollToItem(newIndex, -anchor.offset)
                    }
                }

                GhostProbeEffect(conversation.conversation.id, mergedItems, listState)

                val currentMergedItems by rememberUpdatedState(mergedItems)
                // The section walk runs INSIDE the snapshotFlow block so that snapshotFlow's
                // built-in dedup compares the resolved `LocalDate?` (O(1)) instead of a
                // `Pair<Int, List<...>>` (O(n) list-equals). See CLAUDE.md "Compose & Flow
                // gotchas" — pairing index+list and adding `.distinctUntilChanged()` here
                // stalled Main for 5–8 s (build 1394 watchdog, restored by PR #472, regressed
                // by `6adcc6b1` dice-battle merge).
                val floatingDateLabel by produceState<LocalDate?>(null, listState) {
                    snapshotFlow {
                        val items = currentMergedItems
                        // boundedFirstVisibleItemIndex guards against the
                        // `Int.MAX_VALUE` "land at bottom" sentinel that
                        // ConversationMessagesPane puts into LazyListState before
                        // LazyColumn's first measure clamps it. Without the clamp
                        // this for-loop walked 2.1B iterations and froze Main for
                        // 6+ s (build 1419 watchdog, restored by PR #473, regressed
                        // by `6adcc6b1` dice-battle merge). See
                        // `boundedFirstVisibleItemIndex` docs and the CLAUDE.md
                        // "Compose & Flow gotchas" rule.
                        val startIdx = listState.boundedFirstVisibleItemIndex(items.size)
                        var date: LocalDate? = null
                        if (startIdx != null) {
                            for (i in startIdx downTo 0) {
                                val item = items.getOrNull(i)
                                if (item is MessageListContentModel.Section) {
                                    date = item.date
                                    break
                                }
                            }
                        }
                        date
                    }.collect { value = it }
                }

                // Gate `animateItem()` until the initial composition burst has settled.
                // animateItem activates `EnterExitTransitionModifierNode` + lookahead
                // measurement, which interleaves badly with `Pre-initializing scroll
                // position at bottom` mutating LazyListState during re-mount. One frame
                // is enough for the initial layout to settle; afterwards animations run
                // normally for live add/remove/move. Keyed on conversation id so switching
                // chats also gets a clean first frame.
                var animationsEnabled by remember(conversation.conversation.id) {
                    mutableStateOf(false)
                }
                LaunchedEffect(conversation.conversation.id) {
                    withFrameNanos { }
                    animationsEnabled = true
                }

                // Per-message "Read more" expanded state, owned here (above the LazyColumn)
                // so an expanded long body survives item recomposition/recycling and does
                // NOT collapse when a new message arrives. Keyed on conversation id so the
                // set clears when switching chats. See LocalExpandedMessages.
                val expandedMessages = remember(conversation.conversation.id) {
                    mutableStateMapOf<Uuid, Boolean>()
                }

                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    if (!uiState.isLoadingMessages) {
                        CompositionLocalProvider(LocalExpandedMessages provides expandedMessages, LocalAgentUiConversation provides agentUiConversation) {
                        LazyColumn(
                            modifier = Modifier.keyboardPanelAnchoredList(bottomPanel, listState)
                                .fillMaxSize().dismissKeyboardOnTap(),
                            state = listState,
                            contentPadding = PaddingValues(
                                top = 24.dp,
                                bottom = 24.dp,
                            )
                        ) {
                            items(
                                mergedItems,
                                key = ::messageListKey,
                                // One contentType per row shape, so scrolling reuses a recycled
                                // item's composition instead of discarding and rebuilding it.
                                // A 45 s device profile of an image-heavy thread (iPhone 15,
                                // release K/N) put 44.8% of main-thread CPU in recomposition and
                                // 35.4% in measure/layout, versus 1.14% for the placeholder blur
                                // that #1370 suspected — reuse is the lever, not the blur.
                                contentType = { item ->
                                    when (item) {
                                        is MessageListContentModel.Message -> "message"
                                        is PendingOutgoingMessage -> "pending"
                                        is MessageListContentModel.Section -> "section"
                                        is MessageListContentModel.System -> "system"
                                        is MessageListContentModel.Moment -> "moment"
                                        is MessageListContentModel.Header -> "header"
                                        is MessageListContentModel.UnreadSeparator -> "unread-separator"
                                        // Both spinner rows render the same composable.
                                        is MessageListContentModel.LoadingOlder,
                                        is MessageListContentModel.LoadingNewer -> "loading"
                                        is MessageListContentModel.LoadServerHistory -> "load-server-history"
                                        else -> null
                                    }
                                },
                            ) { item ->
                                when (item) {
                                    is MessageListContentModel.Header -> {
                                        Column(
                                            modifier = if (animationsEnabled) Modifier.animateItem() else Modifier
                                        ) {
                                            AvatarNameDisplay(
                                                modifier = Modifier.fillMaxWidth()
                                                    .padding(horizontal = 16.dp)
                                                    .padding(bottom = 16.dp),
                                                displayName = if (conversation.conversation.isWithSelf) stringResource(
                                                    MR.string.chat_note_to_self
                                                ) else conversation.getDisplayName(
                                                    youLabel = stringResource(
                                                        MR.string.you
                                                    )
                                                ),
                                                avatarModel = conversation.conversation.avatarModel,
                                                onClick = {
                                                    onUiAction(
                                                        ConversationListUiAction.ShowConversationSettings(
                                                            conversation.conversation
                                                        )
                                                    )
                                                }
                                            )

                                            if (conversation.conversation.isGroupConversation) {
                                                GroupMemberNamesCard(
                                                    modifier = Modifier.fillMaxWidth()
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 16.dp),
                                                    // TODO - how to get list of nice display names
                                                    participantNames =
                                                        conversation
                                                            .participants
                                                            .filter { it.odinId != uiState.ownerSession?.odinId }
                                                            .map { it.name }
                                                            .toPersistentList(),
                                                )
                                            }
                                        }
                                    }

                                    is MessageListContentModel.Section -> {
                                        Box(
                                            modifier = if (animationsEnabled) Modifier.animateItem() else Modifier
                                        ) {
                                            MessagesSection(text = getDateSectionLabel(item.date))
                                        }
                                    }

                                    is MessageListContentModel.System -> {
                                        Box(
                                            modifier = if (animationsEnabled) Modifier.animateItem() else Modifier
                                        ) {
                                            val notice = item.emergencyLocate
                                            if (notice != null) EmergencyLocateNoticeRow(notice) else MessagesSystemMessage(text = item.text)
                                        }
                                    }

                                    is MessageListContentModel.Moment -> {
                                        Box(
                                            modifier = if (animationsEnabled) Modifier.animateItem() else Modifier
                                        ) {
                                            MomentStatusLine(
                                                line = item,
                                                onClick = { onUiAction(ConversationListUiAction.OpenMoment(item.messageIds)) },
                                            )
                                        }
                                    }

                                    is MessageListContentModel.UnreadSeparator -> {
                                        Box(
                                            modifier = if (animationsEnabled) {
                                                Modifier.animateItem(
                                                    fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                                    fadeOutSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
                                                )
                                            } else {
                                                Modifier
                                            },
                                        ) {
                                            UnreadMessagesSeparator()
                                        }
                                    }

                                    is MessageListContentModel.Message -> {
                                        val isFocused = uiState.searchResultMessageIds.getOrNull(
                                            uiState.currentSearchResultIndex
                                        ) == item.message.id
                                        val showAuthorName = conversation.conversation.isGroupConversation &&
                                            (item.clusterPosition == MessageClusterPosition.ALONE ||
                                                item.clusterPosition == MessageClusterPosition.START)
                                        val isHighlighted = uiState.highlightedMessageId == item.message.id
                                        val highlightAlpha by animateFloatAsState(
                                            targetValue = if (isHighlighted) 0.15f else 0f,
                                            animationSpec = if (isHighlighted) MaterialTheme.motionScheme.defaultEffectsSpec()
                                            else MaterialTheme.motionScheme.slowEffectsSpec(),
                                        )
                                        LaunchedEffect(isHighlighted) {
                                            if (!isHighlighted) return@LaunchedEffect
                                            delay(1200L)
                                            onUiAction(ConversationListUiAction.ClearHighlightedMessage)
                                        }
                                        Box(
                                            modifier = (if (animationsEnabled) Modifier.animateItem() else Modifier)
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = highlightAlpha))
                                        ) {
                                            val inMoments = remember(item.message, uiState.moments) {
                                                uiState.moments?.holds(item.message) == true
                                            }
                                            CompositionLocalProvider(LocalMessageInMoments provides inMoments) {
                                                MessageItem(
                                                    message = item.message,
                                                    userDefaultReactions = uiState.userDefaultReactions,
                                                    decryptedFiles = uiState.decryptedFiles,
                                                    currentOdinId = uiState.ownerSession?.odinId?.domainName
                                                        ?: "",
                                                    renderAuthorName = showAuthorName,
                                                    isGroupConversation = conversation.conversation.isGroupConversation,
                                                    clusterPosition = item.clusterPosition,
                                                    animatedVisibilityScope = animatedVisibilityScope,
                                                    sharedTransitionScope = sharedTransitionScope,
                                                    onUiAction = onUiAction,
                                                    downloadingFiles = uiState.downloadingFiles,
                                                    uploadStatus = uiState.uploadProgress[item.message.id],
                                                    replyMessages = replyMessages,
                                                    allDiceDescriptors = allDiceDescriptors,
                                                    searchQuery = uiState.searchQuery,
                                                    isCurrentSearchResult = isFocused,
                                                    chainCap = chainCap,
                                                    ownLiveShareUntilMs = uiState.ownLiveShareUntilMs,
                                                    onCopyText = copyToClipboard,
                                                    savedStickerSourceIds = savedStickerSourceIds,
                                                    myMarks = uiState.moments?.let { it.mine[item.message.id].orEmpty() },
                                                    othersMarks = uiState.moments?.others?.get(item.message.id).orEmpty(),
                                                    momentBusy = item.message.id in uiState.momentsBusy,
                                                )
                                            }
                                        }
                                    }

                                    is PendingOutgoingMessage -> {
                                        Box(
                                            modifier = if (animationsEnabled) Modifier.animateItem() else Modifier
                                        ) {
                                            PendingMessageBubble(
                                                message = item,
                                                uploadStatus = uiState.uploadProgress[item.id],
                                            )
                                        }
                                    }

                                    is MessageListContentModel.LoadingOlder,
                                    is MessageListContentModel.LoadingNewer -> {
                                        // The row is a "more exists" placeholder keeping the Header
                                        // honest; it only animates while a fetch is in flight — an
                                        // idle perpetual spinner reads as a hang.
                                        val isFetching =
                                            if (item is MessageListContentModel.LoadingOlder) uiState.isLoadingOlder
                                            else uiState.isLoadingNewer
                                        Box(
                                            modifier = (if (animationsEnabled) Modifier.animateItem() else Modifier)
                                                .fillMaxWidth()
                                                .padding(vertical = 16.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(modifier = Modifier.size(24.dp)) {
                                                if (isFetching) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(24.dp),
                                                        strokeWidth = 2.dp,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    is MessageListContentModel.LoadServerHistory -> {
                                        Box(
                                            modifier = (if (animationsEnabled) Modifier.animateItem() else Modifier)
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (uiState.isLoadingOlderFromServer) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                TextButton(
                                                    onClick = {
                                                        onUiAction(
                                                            ConversationListUiAction.LoadOlderMessagesFromServer(
                                                                conversation.conversation.id
                                                            )
                                                        )
                                                    }
                                                ) {
                                                    Text(stringResource(MR.string.chat_load_older_messages))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            // If only one message item (the header) show no messages info
                            if (uiState.messages.size == 1 && pendingForConvo.isEmpty()) {
                                item { EmptyListItem(stringResource(MR.string.chat_no_messages)) }
                            }
                            listEnd()
                        }
                        }
                        HomebaseVerticalScrollbar(
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                            state = listState
                        )

                        Column(
                            modifier = Modifier.align(Alignment.TopCenter)
                                .padding(top = 8.dp),
                        ) {
                            var lastDateText by remember { mutableStateOf("") }
                            floatingDateLabel?.let { lastDateText = getDateSectionLabel(it) }

                            AnimatedVisibility(
                                visible = showFloatingDate && floatingDateLabel != null,
                                enter = slideInVertically(
                                    initialOffsetY = { -it },
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                exit = slideOutVertically(
                                    targetOffsetY = { -it },
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                            ) {
                                Surface(
                                    shape = FloatingDateShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shadowElevation = 4.dp,
                                ) {
                                    Text(
                                        text = lastDateText,
                                        modifier = Modifier.padding(
                                            horizontal = 12.dp,
                                            vertical = 6.dp,
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            JumpToMentionButton(
                                visible = showScrollToBottom && uiState.nextMention != null,
                                count = uiState.nextMention?.pendingCount ?: 0,
                                onClick = { onUiAction(ConversationListUiAction.JumpToNextMention) },
                            )
                            ScrollToBottomButton(
                                visible = showScrollToBottom,
                                unreadCount = conversation.conversation.unreadCount,
                                onClick = {
                                    if (uiState.hasNewerMessages) {
                                        // Deep in history: the bottom of the loaded
                                        // window isn't the latest message, so a plain
                                        // animateScrollToItem(last) would land mid-history.
                                        // Reload the latest page instead — the VM marks
                                        // the reload pending-scroll-to-latest and the
                                        // resulting emission carries a triggerScroll
                                        // bottom anchor (resolveScrollToLatestPosition)
                                        // that ConversationMessagesPane scrolls to.
                                        // (Auto-follow can't do this: it only fires on
                                        // list growth while already at the bottom, but
                                        // this reload shrinks the window from up in
                                        // history.)
                                        onUiAction(ConversationListUiAction.ScrollToLatest(conversation.conversation.id))
                                    } else {
                                        coroutineScope.launch { listState.animateScrollToNewestItem() }
                                    }
                                },
                            )
                        }

                    } else {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    if (sharedSnackbarHost == null) SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
                }

                AnimatedVisibility(
                    visible = uiState.isSearchActive,
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    Surface(
                        shadowElevation = 4.dp,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val resultCount = uiState.searchResultMessageIds.size
                            Text(
                                text = if (uiState.searchQuery.isEmpty()) {
                                    ""
                                } else if (resultCount == 0) {
                                    stringResource(MR.string.chat_message_search_no_results)
                                } else {
                                    stringResource(
                                        MR.string.chat_message_search_result_count,
                                        resultCount - uiState.currentSearchResultIndex,
                                        resultCount,
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { onUiAction(ConversationListUiAction.SearchMessagesNavigatePrevious) },
                                enabled = uiState.currentSearchResultIndex > 0,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowUp,
                                    contentDescription = stringResource(MR.string.chat_previous_result),
                                )
                            }
                            IconButton(
                                onClick = { onUiAction(ConversationListUiAction.SearchMessagesNavigateNext) },
                                enabled = uiState.currentSearchResultIndex < uiState.searchResultMessageIds.size - 1,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = stringResource(MR.string.chat_next_result),
                                )
                            }
                        }
                    }
                }

                Surface(tonalElevation = 0.dp) {
                    if (conversation.conversation.conversationState == ConversationState.Left) {
                        Box(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_group_you_left),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (conversation.conversation.conversationState == ConversationState.Removed) {
                        Box(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_group_you_were_removed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (conversation.conversation.conversationState == ConversationState.RejoinPending) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_group_rejoin_pending_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ElevatedButton(onClick = {
                                    onUiAction(ConversationListUiAction.AcceptRejoin(conversation.conversation.id))
                                }) {
                                    Text(stringResource(MR.string.chat_group_rejoin_accept))
                                }
                                ElevatedButton(onClick = {
                                    onUiAction(ConversationListUiAction.DeclineRejoin(conversation.conversation.id))
                                }) {
                                    Text(stringResource(MR.string.chat_group_rejoin_decline))
                                }
                            }
                        }
                    } else if (conversation.oneOnOneConnectionStatus is OneOnOneConnectionStatus.NotConnected) {
                        val status = conversation.oneOnOneConnectionStatus
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_not_connected_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ElevatedButton(onClick = {
                                onUiAction(
                                    ConversationListUiAction.OpenSendConnectionRequestDialog(
                                        status.otherOdinId
                                    )
                                )
                            }) {
                                Text(stringResource(MR.string.chat_not_connected_send_request))
                            }
                        }
                    } else if (conversation.oneOnOneConnectionStatus is OneOnOneConnectionStatus.OutgoingRequestPending) {
                        val status = conversation.oneOnOneConnectionStatus
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_not_connected_outgoing_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ElevatedButton(onClick = {
                                onUiAction(
                                    ConversationListUiAction.OpenConnectionRequestInOwnerConsole(
                                        status.otherOdinId
                                    )
                                )
                            }) {
                                Text(stringResource(MR.string.chat_not_connected_view_request))
                            }
                        }
                    } else if (conversation.oneOnOneConnectionStatus is OneOnOneConnectionStatus.IncomingRequestPending) {
                        val status = conversation.oneOnOneConnectionStatus
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_not_connected_incoming_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ElevatedButton(onClick = {
                                onUiAction(
                                    ConversationListUiAction.OpenConnectionRequestInOwnerConsole(
                                        status.otherOdinId
                                    )
                                )
                            }) {
                                Text(stringResource(MR.string.chat_not_connected_review_request))
                            }
                        }
                    } else if (!uiState.isSearchActive) {
                        var showSendButton by remember { mutableStateOf(false) }
                        var isRecordingActive by remember { mutableStateOf(false) }

                        val performSend = { text: String, attachments: List<id.homebase.chat.services.renderer.PayloadRenderer> ->
                            val hasContent = text.isNotBlank() ||
                                attachments.any { it !is id.homebase.chat.services.renderer.LinkPreviewRenderer }
                            if (hasContent) {
                                if (uiState.isEditingMessageId != null) {
                                    onUiAction(ConversationListUiAction.EditMessageSave)
                                } else {
                                    onUiAction(
                                        ConversationListUiAction.SendMessage(
                                            conversationId = conversation.conversation.id,
                                            payloadRenderers = attachments,
                                        )
                                    )
                                    payloadRenderers = emptyList()
                                }
                            }
                        }

                        val showKeyboard: () -> Unit = {
                            bottomPanel.closeForKeyboard()
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        }

                        val togglePanel = { content: ComposerPanel ->
                            if (bottomPanel.isOpen && panelContent == content && !isKeyboardVisible) {
                                if (wasKeyboardVisible) showKeyboard() else bottomPanel.close()
                            } else {
                                if (isKeyboardVisible) {
                                    wasKeyboardVisible = true
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                } else {
                                    wasKeyboardVisible = false
                                }
                                panelContent = content
                                bottomPanel.open()
                            }
                        }
                        val toggleAttachmentSheet = { togglePanel(ComposerPanel.Attachments) }
                        val toggleEmojiSheet = { togglePanel(ComposerPanel.Emoji) }

                        UnifiedInputBubble(
                            replyToMessage = uiState.replyToMessage,
                            replyToPayloadKey = uiState.replyToPayloadKey,
                            onDismissReply = {
                                onUiAction(ConversationListUiAction.CancelReplyToMessage)
                            },
                            editExistingMode = uiState.isEditingMessageId != null,
                            showSendButton = showSendButton,
                            isRecordingActive = isRecordingActive,
                            isSendingMessage = uiState.isSendingMessage,
                            enterSendsMessage = enterSendsMessage,
                            onSendMessage = {
                                performSend(textFieldState.toMessageMarkdown(), payloadRenderers)
                            },
                            onCancelEdit = {
                                onUiAction(ConversationListUiAction.CancelEditMessage)
                            },
                            onAddAttachmentClick = { toggleAttachmentSheet() },
                            modifier = Modifier.focusProperties { canFocus = inputFocusable }.keepSnackbarsAbove(),
                            attachmentActions = popoverAttachmentActions,
                            onAttachmentPopoverDismissed = { focusRequester.requestFocus() },
                        ) {
                            MessageInputBar(
                                textFieldState = textFieldState,
                                recordingData = recordingData,
                                focusRequester = focusRequester,
                                editExistingMode = uiState.isEditingMessageId != null,
                                showingEmojiSheet = bottomPanel.isOpen && panelContent == ComposerPanel.Emoji,
                                isSendingMessage = uiState.isSendingMessage,
                                showActionButtons = false,
                                onSendStateChanged = { showSendButton = it },
                                onRecordingStateChanged = { isRecordingActive = it },
                                payloadRenderers = payloadRenderers,
                                onPayloadRenderersChange = { payloadRenderers = it },
                                onSendMessage = { text, attachments -> performSend(text, attachments) },
                                mentionTargets = if (conversation.conversation.isGroupConversation) {
                                    conversation.participants
                                } else {
                                    emptyList()
                                },
                                onEmojiClick = if (composerPopovers) {
                                    { bottomPanel.close() }
                                } else {
                                    toggleEmojiSheet
                                },
                                onKeyboardClick = { showKeyboard() },
                                onFocused = { bottomPanel.closeForKeyboard() },
                                onAddAttachmentClick = { toggleAttachmentSheet() },
                                onCameraClick = onCameraClick,
                                onRecordingStarted = {
                                    onUiAction(
                                        ConversationListUiAction.StartRecording(
                                            conversation.conversation.id
                                        )
                                    )
                                },
                                onRecordingStopped = { onUiAction(ConversationListUiAction.StopRecording) },
                                onRecordingCancelled = { onUiAction(ConversationListUiAction.CancelRecording) },
                                onRecordingHelp = { onUiAction(ConversationListUiAction.ShowRecordingHelp) },
                                onPasteImage = { imageBytes ->
                                    onUiAction(
                                        ConversationListUiAction.AttachClipboardImage(
                                            conversationId = conversation.conversation.id,
                                            imageBytes = imageBytes,
                                        )
                                    )
                                },
                                onEditLast = editLast@{
                                    val target = uiState.lastEditableMessage() ?: return@editLast false
                                    onUiAction(
                                        ConversationListUiAction.EditMessage(
                                            messageId = target.id,
                                            versionTag = target.versionTag,
                                            ignoreDraft = false,
                                        )
                                    )
                                    true
                                },
                                attachmentActions = popoverAttachmentActions,
                                emojiPopoverContent = if (composerPopovers) {
                                    {
                                        ExpressionPanel(
                                            conversationId = conversation.conversation.id,
                                            onUiAction = onUiAction,
                                            onBackSpace = { textFieldState.programmaticBackspace() },
                                            onEmojiSelected = { textFieldState.addTextAfterSelection(it) },
                                            modifier = Modifier.fillMaxSize(),
                                            searchFirst = true,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onCancelEdit = { onUiAction(ConversationListUiAction.CancelEditMessage) },
                            )
                        }
                    } // else (not Left)
                }

                Box(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .keyboardPanelSlot(bottomPanel)
                ) {
                    if (bottomPanel.isPanelComposed) {
                        when (panelContent) {
                            ComposerPanel.Emoji -> ExpressionPanel(
                                conversationId = conversation.conversation.id,
                                onUiAction = onUiAction,
                                onBackSpace = { textFieldState.programmaticBackspace() },
                                onEmojiSelected = { textFieldState.addTextAfterSelection(it) },
                                modifier = Modifier.fillMaxSize(),
                            )
                            ComposerPanel.Attachments -> Column(
                                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            ) {
                                // GalleryCache only exists on Android/iOS; elsewhere the strip would be empty.
                                if (isMobile()) {
                                    AttachmentGallery(
                                        onImagesSelected = { images ->
                                            bottomPanel.close()
                                            onUiAction(
                                                ConversationListUiAction.AttachGalleryItem(
                                                    conversationId = conversation.conversation.id,
                                                    files = images
                                                )
                                            )
                                        },
                                    )
                                }
                                AttachmentOptions(attachmentActions, onPicked = { bottomPanel.close() })
                            }
                        }
                    }
                }
            }

            FileDropOverlay(
                preview = dropPreview,
                wording = ChatDropWording,
                modifier = Modifier.matchParentSize(),
            )
        } // Box (clipToBounds)
    }

    if (showEventComposer) {
        EventComposerSheet(
            conversationId = conversation.conversation.id,
            onDismiss = { showEventComposer = false },
            onSent = { showEventComposer = false },
        )
    }

    if (showGroodleComposer) {
        GroodleComposerSheet(
            conversationId = conversation.conversation.id,
            onDismiss = { showGroodleComposer = false },
            onSent = { showGroodleComposer = false },
        )
    }

    if (showPollComposer) {
        PollComposerSheet(
            conversationId = conversation.conversation.id,
            onDismiss = { showPollComposer = false },
            onSent = { showPollComposer = false },
        )
    }

    if (showDiceRollComposer) {
        DiceRollComposerSheet(
            conversationId = conversation.conversation.id,
            onDismiss = { showDiceRollComposer = false },
            onSent = { showDiceRollComposer = false },
        )
    }

    val battleTarget = uiState.battleTargetMessage
    if (battleTarget != null) {
        BattleRollSheet(
            parentMessage = battleTarget,
            chainDescriptors = allDiceDescriptors,
            onDismiss = { onUiAction(ConversationListUiAction.CancelBattleDiceRoll) },
            onSent = { onUiAction(ConversationListUiAction.CancelBattleDiceRoll) },
        )
    }
    } // CompositionLocalProvider
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationContentSheets(
    uiState: MessageListUiState,
    onUiAction: (ConversationListUiAction) -> Unit,
) {
    val youLabel = stringResource(MR.string.you)
    when (val sheet = uiState.uiSheet) {
        null -> {}
        is MessageListUiSheet.ConnectIdentities -> {
            ConnectIdentitiesSheet(
                identities = sheet.identities,
                onDismiss = { onUiAction(ConversationListUiAction.DismissSheet) },
                onConnect = {
                    onUiAction(ConversationListUiAction.OpenSendConnectionRequestDialog(it))
                },
            )
        }

        is MessageListUiSheet.ForwardMessage -> {
            val sheetState = rememberBottomSheetState(SheetValue.Hidden)
            val scope = rememberCoroutineScope()

            val filteredRecipients = remember(sheet.searchTextState.text) {
                sheet.recipients.matching(sheet.searchTextState.text.toString(), youLabel)
            }

            ModalBottomSheet(
                onDismissRequest = { onUiAction(ConversationListUiAction.DismissSheet) },
                sheetState = sheetState,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    RecipientPicker(
                        title = stringResource(MR.string.chat_message_forward_to),
                        search = sheet.searchTextState,
                        recipientGroups = filteredRecipients,
                        selectedRecipients = sheet.selectedRecipients,
                        listModifier = Modifier.weight(1f),
                        onRecipientSelected = {
                            onUiAction(ConversationListUiAction.ForwardMessageSelectRecipient(it))
                            scope.launch {
                                sheetState.expand()
                            }
                        }
                    )
                    AnimatedVisibility(
                        visible = sheet.selectedRecipients.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        ) {
                            HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = sheet.selectedRecipients.joinToString { it.name },
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                BlueBackgroundIconButton(
                                    onClick = {
                                        onUiAction(
                                            ConversationListUiAction.ForwardMessageSend(
                                                sheet.message,
                                                sheet.selectedRecipients
                                            )
                                        )
                                        // Dismiss optimistically — the sheet is an intent picker, not a
                                        // progress dialog. Errors surface via snackbar. Animate-hiding
                                        // before clearing state avoids the ghost-scrim freeze that
                                        // occurs when ModalBottomSheet is yanked from composition.
                                        scope.launch {
                                            sheetState.hide()
                                            onUiAction(ConversationListUiAction.DismissSheet)
                                        }
                                    },
                                    enabled = !uiState.isSendingMessage,
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = stringResource(MR.string.chat_send_message_button),
                                )
                            }
                        }
                    }
                }
            }
        }

        is MessageListUiSheet.PinnedMessages -> {
            PinnedMessagesSheet(
                pinnedMessages = uiState.pinnedMessages,
                onUiAction = onUiAction,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinnedMessagesSheet(
    pinnedMessages: ImmutableList<MessageUiModel>,
    onUiAction: (ConversationListUiAction) -> Unit,
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden)
    ModalBottomSheet(
        onDismissRequest = { onUiAction(ConversationListUiAction.DismissSheet) },
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(MR.string.chat_pinned_messages_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp),
            )
            if (pinnedMessages.isEmpty()) {
                Text(
                    text = stringResource(MR.string.chat_pinned_messages_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(pinnedMessages, key = { it.id }) { message ->
                        val sender = message.displayName
                            .ifBlank { message.originalAuthor?.domainName.orEmpty() }
                        val body = message.pinnedPreviewBody().truncateToCodePoints(80)
                        val previewText = if (sender.isBlank()) body else "$sender: $body"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onUiAction(ConversationListUiAction.DismissSheet)
                                    onUiAction(ConversationListUiAction.ScrollToMessageId(message.id))
                                }
                                .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PushPin,
                                contentDescription = stringResource(MR.string.chat_pinned_icon),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = previewText.withEmojiFont(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { onUiAction(ConversationListUiAction.UnpinMessage(message.id)) },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(MR.string.chat_unpin_message),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectIdentitiesSheet(
    identities: List<OdinId>,
    onDismiss: () -> Unit,
    onConnect: (OdinId) -> Unit,
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden)
    val scrollState = rememberScrollState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp).verticalScroll(scrollState)
        ) {
            identities.forEach { odinId ->
                ConnectIdentityRow(
                    odinId = odinId,
                    onConnect = { onConnect(odinId) },
                )
            }
        }
    }
}

@Composable
private fun ConnectIdentityRow(
    odinId: OdinId,
    onConnect: () -> Unit,
) {
    val resolvedName = rememberContactName(odinId)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IdentityAvatar(
            odinId = odinId,
            displayName = resolvedName,
            options = AvatarOptions(size = 36.dp, fontSize = 14.sp),
            sharedTransitionScope = null,
            animatedVisibilityScope = null,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = resolvedName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        ElevatedButton(onClick = onConnect) {
            Text(stringResource(MR.string.connect))
        }
    }
}

/** A "send to" sheet's body: its title, a search, and the recipients it leaves. */
@Composable
fun RecipientPicker(
    title: String,
    search: TextFieldState,
    recipientGroups: List<RecipientGroupModel>,
    selectedRecipients: List<RecipientModel>,
    listModifier: Modifier,
    onRecipientSelected: (RecipientModel) -> Unit,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 24.dp),
    )
    Spacer(modifier = Modifier.height(16.dp))
    StyledSearchTextField(
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
        textFieldState = search,
        showSearchIcon = false,
        placeHolderText = stringResource(MR.string.search),
    )
    Spacer(modifier = Modifier.height(16.dp))
    RecipientsSelectorList(
        modifier = listModifier,
        recipientGroups = recipientGroups,
        selectedRecipients = selectedRecipients,
        onRecipientSelected = onRecipientSelected,
    )
}

@Composable
fun RecipientsSelectorList(
    modifier: Modifier = Modifier,
    recipientGroups: List<RecipientGroupModel>,
    selectedRecipients: List<RecipientModel>,
    onRecipientSelected: (RecipientModel) -> Unit,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
    ) {
        recipientGroups.forEach { group ->
            if (group.recipientType != RecipientType.You) {
                item {
                    Text(
                        text = group.recipientType.translatedName(),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
            items(group.recipients) { recipient ->
                RecipientItem(
                    recipientModel = recipient,
                    isSelected = selectedRecipients.contains(recipient),
                    onRecipientSelected = {
                        onRecipientSelected(it)
                    },
                )
            }
        }
    }
}

@Composable
private fun RecipientType.translatedName(): String {
    return when (this) {
        RecipientType.You -> ""
        RecipientType.Recents -> stringResource(MR.string.recents)
        RecipientType.Contacts -> stringResource(MR.string.contacts)
        RecipientType.Groups -> stringResource(MR.string.groups)
    }
}

@Composable
fun RecipientItem(
    recipientModel: RecipientModel,
    isSelected: Boolean,
    onRecipientSelected: (RecipientModel) -> Unit,
) {
    when (recipientModel) {
        is RecipientModel.Contact -> {
            ContactItem(
                name = recipientModel.contact.name,
                subTitle = recipientModel.contact.odinId.domainName,
                selectionMode = true,
                isSelected = isSelected,
                odinId = recipientModel.contact.odinId,
                onContactClick = {
                    onRecipientSelected(recipientModel)
                },
            )
        }

        is RecipientModel.Conversation -> {
            GroupOrConversationItem(
                avatarModel = recipientModel.conversation.conversation.avatarModel,
                name = recipientModel.conversation.getDisplayName(youLabel = stringResource(MR.string.you)),
                selectionMode = true,
                isSelected = isSelected,
                onContactClick = {
                    onRecipientSelected(recipientModel)
                },
            )
        }
    }

}

private val FloatingDateShape = RoundedCornerShape(12.dp)

@Composable
private fun getDateSectionLabel(messageDate: LocalDate): String {
    val timezone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(timezone).date
    return dateSectionLabel(
        messageDate = messageDate,
        today = today,
        todayLabel = stringResource(MR.string.time_today),
        yesterdayLabel = stringResource(MR.string.time_yesterday),
    )
}

internal fun dateSectionLabel(
    messageDate: LocalDate,
    today: LocalDate,
    todayLabel: String,
    yesterdayLabel: String,
): String {
    val yesterday = today.minus(1, DateTimeUnit.DAY)

    return when (messageDate) {
        today -> todayLabel
        yesterday -> yesterdayLabel
        else -> {
            val format = LocalDate.Format {
                monthName(MonthNames.ENGLISH_ABBREVIATED)
                char(' ')
                day()
                if (messageDate.year != today.year) {
                    chars(", ")
                    year()
                }
            }
            messageDate.format(format)
        }
    }
}

private const val JUMP_ANIMATED_ROWS = 3

// Snap to a few rows short of the target and animate only the rest: a long animated scroll is slow, and
// a page loading mid-flight shifts every index under it.
internal fun LazyListState.requestJumpStart(index: Int) {
    val from = firstVisibleItemIndex
    if (index < from - JUMP_ANIMATED_ROWS) requestScrollToItem(index + JUMP_ANIMATED_ROWS)
    else if (index > from + JUMP_ANIMATED_ROWS) requestScrollToItem(index - JUMP_ANIMATED_ROWS)
}

// Zero height and last: scrolling to the last index shows all of a tall newest row, and that index is visible only once the row is.
internal fun LazyListScope.listEnd() = item(key = LIST_END_KEY, contentType = LIST_END_KEY) {}

internal const val LIST_END_KEY = "list-end"

private data class ListEndSample(val total: Int, val overflow: Int?, val atEnd: Boolean, val firstIndex: Int, val firstOffset: Int)

@Composable
internal fun AutoFollowNewItems(
    listState: LazyListState,
    key: Any?,
    bottomItem: State<Pair<Uuid?, Boolean>>,
    hasNewerMessages: State<Boolean>,
) {
    LaunchedEffect(listState, key) {
        var previousTotal = 0
        var wasAtBottom = false
        var previousBottomKey: Uuid? = null
        snapshotFlow {
            val info = listState.layoutInfo
            info.totalItemsCount to (info.visibleItemsInfo.lastOrNull()?.index ?: -1)
        }.collect { (total, lastVisibleIndex) ->
            val (bottomKey, bottomMine) = bottomItem.value
            val grew = total > previousTotal && previousTotal > 0
            // Own-send: the bottom item is the user's AND it just changed (a new
            // message/placeholder landed at the end), so follow it down even when
            // the user had scrolled up into history.
            val myNewBottom = bottomMine && bottomKey != null && bottomKey != previousBottomKey
            if (grew && (wasAtBottom || myNewBottom) &&
                !hasNewerMessages.value
            ) {
                listState.animateScrollToItemUnlessPreempted(total - 1)
            }
            previousBottomKey = bottomKey
            // "At the bottom" = the last item is currently visible. This mirrors
            // the scroll-to-bottom FAB's own visibility test (line ~341) and,
            // unlike canScrollForward, does NOT require scrolling the final pixels
            // into the 24.dp bottom content padding — so a fully-visible last
            // message already counts as "at the bottom" and a newly-arrived
            // message auto-follows. Recorded BEFORE the next snapshot so a
            // subsequent growth sees the pre-growth scroll state (at the moment
            // the new item lands, lastVisibleIndex still points at the old last
            // item, which is why we read it from the prior emission here).
            wasAtBottom = total > 0 && lastVisibleIndex >= total - 1
            previousTotal = total
        }
    }
}

// A list that sat at its end stays there when anything pushes its end down without adding a row: a row
// growing in place (reaction pill, preview, media) or the viewport shrinking from above (pinned bar,
// banners). LazyColumn keeps its first item anchored, so either would slide the newest row under the composer.
@Composable
internal fun KeepListEndInView(listState: LazyListState, key: Any?) {
    LaunchedEffect(listState, key) {
        var previousTotal = -1
        var wasAtEnd = false
        var previousFirstIndex = -1
        var previousFirstOffset = -1
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
            ListEndSample(
                info.totalItemsCount,
                last?.let { it.offset + it.size + info.afterContentPadding - info.viewportEndOffset },
                !listState.canScrollForward,
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
            )
        }.collect { sample ->
            // A push keeps the first visible row anchored; a scroll (a jump to a message) moves it.
            val pushed = wasAtEnd && !sample.atEnd && sample.total == previousTotal &&
                sample.firstIndex == previousFirstIndex && sample.firstOffset == previousFirstOffset
            previousTotal = sample.total
            previousFirstIndex = sample.firstIndex
            previousFirstOffset = sample.firstOffset
            if (pushed && !listState.isScrollInProgress) {
                // Not scrollBy: that force-remeasures synchronously, and on skiko this collector can resume inside layout.
                val overflow = sample.overflow
                if (overflow != null) {
                    listState.requestScrollToItem(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset + overflow,
                    )
                } else {
                    listState.requestScrollToItem(sample.total - 1)
                }
            } else {
                wasAtEnd = sample.atEnd
            }
        }
    }
}

/**
 * A single `animateScrollToItem(totalItemsCount - 1)` goes stale mid-flight: a
 * `nearTop` prepend lands while it animates, shifting every index by a page, and
 * its scroll compensation cancels the animation — so it finishes on a mid-history
 * row. Re-aim until the list really ends in view.
 */
internal suspend fun LazyListState.animateScrollToNewestItem() {
    repeat(SCROLL_TO_NEWEST_ATTEMPTS) {
        val target = layoutInfo.totalItemsCount - 1
        if (target < 0) return
        animateScrollToItemUnlessPreempted(target)
        if (layoutInfo.visibleItemsInfo.lastOrNull()?.index == layoutInfo.totalItemsCount - 1) return
    }
}

private suspend fun LazyListState.animateScrollToItemUnlessPreempted(index: Int) {
    try {
        animateScrollToItem(index)
    } catch (e: CancellationException) {
        // Compose's MutationInterruptedException is internal; a still-active context means
        // another scroll took the list over, not the caller going away.
        if (!currentCoroutineContext().isActive) throw e
    }
}

@Composable
internal fun JumpToMentionButton(
    visible: Boolean,
    count: Int,
    onClick: () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BadgedBox(badge = { CountBadge(count) }) {
                SmallFloatingActionButton(
                    onClick = onClick,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AlternateEmail,
                        contentDescription = stringResource(MR.string.chat_jump_to_mention),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CountBadge(count: Int) {
    androidx.compose.animation.AnimatedVisibility(
        visible = count > 0,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
    ) {
        val badgeScale = remember { Animatable(1f) }
        var previousCount by remember { mutableIntStateOf(count) }
        LaunchedEffect(count) {
            if (count > previousCount) {
                badgeScale.animateTo(
                    targetValue = 1f,
                    animationSpec = keyframes {
                        durationMillis = 300
                        1.25f at 100
                        0.95f at 200
                        1f at 300
                    },
                )
            }
            previousCount = count
        }
        Badge(
            modifier = Modifier.graphicsLayer {
                scaleX = badgeScale.value
                scaleY = badgeScale.value
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Text(text = if (count > 999) "999+" else count.toString())
        }
    }
}

@Composable
internal fun ScrollToBottomButton(
    visible: Boolean,
    unreadCount: Int,
    onClick: () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
    ) {
        BadgedBox(
            badge = { CountBadge(unreadCount) },
        ) {
            SmallFloatingActionButton(
                onClick = onClick,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(MR.string.chat_scroll_to_bottom),
                )
            }
        }
    }
}

private val ChatDropWording = FileDropWording(MR.string.chat_drop_files_title, MR.string.chat_drop_files_subtitle, MR.string.chat_drop_folders_title)
