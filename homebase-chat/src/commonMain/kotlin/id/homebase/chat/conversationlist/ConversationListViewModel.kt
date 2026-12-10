package id.homebase.chat.conversationlist

import id.homebase.api.client.payload.PayloadReader
import id.homebase.core.settings.sendQuality
import id.homebase.core.settings.SendQualityApp
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.client.KeyHeader
import id.homebase.api.reporting.ReportingUrlProvider
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.effectiveOwnerSessionFlow
import id.homebase.api.client.auth.synthesizeOwnerSession
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.core.emoji.EmojiNormalization.distinctByEmoji
import id.homebase.api.file.FileOperationsProvider
import id.homebase.chat.contactcard.VCardDescriptorFactory
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateBack
import id.homebase.chat.conversationlist.ConversationListUiEvent.NavigateToNewConversation
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.data.ConversationState
import id.homebase.chat.agentui.foldAgentUiReplies
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.viewonce.ViewOnceActions
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatMessagesData
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.livelocation.ShareBackResult
import id.homebase.chat.services.livelocation.conversationLiveSharePinUntilMs
import id.homebase.chat.services.livelocation.globalLiveSharePinUntilMs
import id.homebase.chat.services.livelocation.liveShareCoverageUntilMs
import id.homebase.chat.services.livelocation.shareLiveLocationBack
import id.homebase.core.location.GpsRequestReason
import id.homebase.core.location.liveShareEndTimeMs
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.convo.matchesConversationQuery
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.core.contacts.ConnectionRequestService
import id.homebase.chat.widget.mentionNamesOf
import id.homebase.core.audio.AudioRecorder
import id.homebase.core.audio.AudioWaveFormGenerator
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.avatars.AppConnectionStatus
import id.homebase.core.config.AppConfig
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.config.stickerLabeledDrive
import id.homebase.core.navigation.ActiveConversation
import id.homebase.core.notifications.PendingNotificationTap
import id.homebase.core.settings.UserPreferences
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.util.ScrollPosition
import id.homebase.core.util.applyDefaultStyling
import id.homebase.core.util.applyMarkDownContent
import id.homebase.core.util.toMessageMarkdown
import id.homebase.resources.chat_error_send_file
import id.homebase.resources.chat_error_send_file_editor_open
import id.homebase.resources.MR
import id.homebase.resources.chat_error_load_conversations
import id.homebase.resources.chat_error_load_messages
import id.homebase.resources.chat_error_load_older_messages
import id.homebase.resources.chat_error_scroll_to_message
import id.homebase.resources.chat_introduce_preflight_in_progress
import id.homebase.resources.chat_location_unavailable
import id.homebase.resources.chat_search_result_conversations
import id.homebase.resources.chat_search_result_messages
import id.homebase.resources.chat_search_result_pinned
import id.homebase.resources.contactbook_error_message
import id.homebase.resources.conversation_jump_message_after_exit
import id.homebase.resources.conversation_jump_message_unavailable
import id.homebase.resources.live_share_ended
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import id.homebase.chat.moments.ConversationMoments
import id.homebase.chat.moments.momentsInWindow
import id.homebase.chat.moments.momentsStrip
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.time.Clock
import kotlin.time.measureTimedValue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

private data class ConnectionStatusContext(
    val connectionMap: Map<id.homebase.api.common.OdinId, id.homebase.api.client.connections.RedactedIdentityConnectionRegistration>,
    val incomingSenders: Set<id.homebase.api.common.OdinId>,
    val outgoingRecipients: Set<id.homebase.api.common.OdinId>,
    val statusKnown: Boolean,
)

/**
 * What triggered a conversation to be opened/loaded. Logged on every [ConversationListViewModel.selectConversation]
 * / loadMessagesForConversation so a burst of opens in the log can be attributed to a cause
 * (a real user tap vs. a deep link vs. a recomposition/restore loop) instead of guessed at.
 */
enum class ConversationLoadTrigger {
    /** User picked a conversation from the list, or a deep link routed through navigation. */
    Navigation,

    /** A notification tap resolved to a now-loaded conversation. */
    NotificationResolved,

    /**
     * Navigation caused by an incoming OS share (homebase-share:// on iOS,
     * ShareReceiverActivity → MainActivity on Android). This is the ONLY trigger
     * that may auto-send a pending share descriptor — see
     * [MessageActionsHandler.processPendingSharedContent].
     */
    ShareIntent,

    /** Caller did not specify — investigate if these show up in a burst. */
    Unknown,
}

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConversationListViewModel(
    private val reportingUrlProvider: ReportingUrlProvider,
    private val conversationStream: ConversationStream,
    private val chatMessageStream: ChatMessageStream,
    private val chatMessageSenderService: ChatMessageSenderService,
    private val chatMessageActionService: ChatMessageActionService,
    private val viewOnceActions: ViewOnceActions,
    private val conversationService: ConversationService,
    private val userPreferences: UserPreferences,
    private val fileOperationsProvider: FileOperationsProvider,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val credentialsManager: CredentialsManager,
    private val ownerAvatarStatus: id.homebase.core.avatars.OwnerAvatarStatus,
    private val audioRecorder: AudioRecorder,
    private val audioWaveFormGenerator: AudioWaveFormGenerator,
    private val eventBus: EventBus,
    private val contactService: ContactService,
    private val connectionService: ConnectionService,
    private val connectionRequestService: ConnectionRequestService,
    private val driveFileProvider: DriveFileProvider,
    private val payloadReader: PayloadReader,
    private val shareContentProcessor: ShareContentProcessor,
    private val vCardDescriptorFactory: VCardDescriptorFactory,
    private val localVideoContextStore: LocalAttachmentContextStore,
    private val pendingNotificationTap: PendingNotificationTap,
    private val cropResultBus: id.homebase.imageeditor.ui.CropResultBus,
    private val drawResultBus: id.homebase.imageeditor.ui.DrawResultBus,
    private val postCreateIntroductionPreflightBus: id.homebase.chat.services.convo.PostCreateIntroductionPreflightBus,
    private val stickerStream: id.homebase.chat.services.sticker.StickerStream,
    private val stickerService: id.homebase.chat.services.sticker.StickerService,
    private val stickerPermissionViewModel: ExtendPermissionViewModel,
    private val liveLocationShareService: id.homebase.chat.services.livelocation.LiveLocationShareService,
    private val liveLocationReceiveStore: id.homebase.chat.services.livelocation.LiveLocationReceiveStore,
    private val liveShareReadiness: id.homebase.chat.services.livelocation.LiveShareReadiness,
    private val locationService: id.homebase.core.location.LocationService,
    // Nullable so tests can build the VM without the sync engine.
    private val driveSyncManager: id.homebase.api.sync.DriveSyncManager? = null,
    private val optionalDriveActivation: id.homebase.core.sync.OptionalDriveActivation? = null,
    private val albumSaver: id.homebase.core.util.AlbumSaver,
    private val vaultFileSaver: id.homebase.core.vault.VaultFileSaver? = null,
    private val developerPreferences: id.homebase.core.settings.DeveloperPreferences,
    private val momentStream: id.homebase.chat.moments.MomentStream,
) : ViewModel() {

    companion object {
        private const val TAG = "ConversationListViewModel"

        // How long the chat-details loading spinner may stay up for one conversation
        // before the watchdog logs it as stuck. Generous so a slow-but-legitimate DB
        // read isn't flagged; the point is to catch a load that never completes/fails.
        private const val SPINNER_WATCHDOG_MS = 8_000L

        // How long the composer must sit idle before its draft is persisted (#1122).
        // Long enough that composing-then-sending normally writes nothing at all.
        private const val DRAFT_IDLE_MS = 2_000L

        private val NEW_CHAT_WAIT = 10.seconds
    }

    private val enricher = ConversationEnricher()
    val ownerSession = ownerSessionRepository.user

    private val _uiState = MutableStateFlow(
        ConversationListUiState(listTopSnapshotId = userPreferences.conversationListTopId)
    )
    val uiState: StateFlow<ConversationListUiState> = _uiState.asStateFlow()

    private val events = ConversationListEvents()
    val uiEvents: Flow<ConversationListUiEvent> = events.events

    private val _messagesUiState = MutableStateFlow(
        MessageListUiState(
            userDefaultReactions = userPreferences.preferredUserReactions
                .distinctByEmoji()
                .toPersistentList(),
            sendQuality = userPreferences.sendQuality(SendQualityApp.Chat),
            momentSendQuality = userPreferences.sendQuality(SendQualityApp.Moments),
        )
    )
    val messagesUiState: StateFlow<MessageListUiState> = _messagesUiState.asStateFlow()

    val conversationSearchTextState = TextFieldState()

    val messagesSearchTextState = TextFieldState()
    val messageInputTextState = RichTextState().applyDefaultStyling()
    private var currentConversationJob: Job? = null

    // Conversations whose next message emission should land the user at the
    // newest message (set by the ScrollToLatest action, consumed once in the
    // message-emission collect block below). Per-conversation so rapid
    // conversation switches can't cross-fire a scroll.
    private val pendingScrollToLatest = mutableSetOf<Uuid>()

    // Unread boundary (lastRead snapshot) frozen at the moment a conversation is
    // opened with unread messages. Keeps the "New messages" separator pinned in
    // place while viewing, even after mark-as-read advances the live lastRead and
    // zeroes unreadCount. Cleared on leave so re-entry recomputes. Keyed per
    // conversation like pendingScrollToLatest.
    private val frozenUnreadBoundary = mutableMapOf<Uuid, Instant>()

    // Mentions at or before this userDate (epoch ms) are already jumped to or read; seeded from the
    // frozen boundary so opening the conversation (which advances lastRead) does not hide the control.
    private val mentionCursor = mutableMapOf<Uuid, Long>()

    // The open conversation's in-memory mention count when the pending mention was last re-read.
    private var mentionCountAtRefresh: Int? = null

    // Signal re-reads its mention count on every conversation change; a mention can arrive while the chat is open.
    private fun refreshLiveMention() {
        val id = _uiState.value.selectedConversationId ?: return
        val convo = _uiState.value.activeConversations.find { it.conversation.id == id }?.conversation ?: return
        if (!shouldRefreshLiveMention(_messagesUiState.value.nextMention, convo.isGroup, convo.unreadMentionCount, mentionCountAtRefresh)) return
        mentionCountAtRefresh = convo.unreadMentionCount
        mentionCursor.getOrPut(id) { mentionCursorSeed(frozenUnreadBoundary[id], convo.lastRead) }
        refreshNextMention(id)
    }

    // Signal's model: a mention stops counting once read, so seeing or jumping to it moves on to the next.
    private fun advancePastMention(target: NextMention) {
        val conversationId = _uiState.value.selectedConversationId ?: return
        mentionCursor[conversationId] = target.userDateMs
        _messagesUiState.update { it.copy(nextMention = null) }
        refreshNextMention(conversationId)
    }

    private var mentionRefreshJob: Job? = null

    private fun refreshNextMention(conversationId: Uuid) {
        val cursor = mentionCursor[conversationId] ?: return
        // Two refreshes can share a cursor, so only the latest may publish.
        mentionRefreshJob?.cancel()
        mentionRefreshJob = viewModelScope.launch {
            val pending = chatMessageStream.nextUnreadMention(conversationId, cursor)?.let {
                NextMention(it.uniqueId, it.userDateMs, chatMessageStream.countUnreadMentions(conversationId, cursor))
            }
            if (mentionCursor[conversationId] == cursor) {
                _messagesUiState.update { it.copy(nextMention = pending) }
            }
        }
    }

    private val jumpCoordinator = MessageJumpCoordinator(
        messagesUiState = _messagesUiState,
        isMessageInWindow = chatMessageStream::isMessageInWindow,
        isExcludedFromView = ::isExcludedFromView,
        loadAroundMessage = chatMessageStream::loadConversationAroundMessage,
        reportUnavailable = ::reportJumpTargetUnavailable,
        reportExcluded = ::reportJumpTargetExcluded,
    )

    private val mediaDownloadHandler = MediaDownloadHandler(
        scope = viewModelScope,
        uiState = _uiState,
        messagesUiState = _messagesUiState,
        payloadReader = payloadReader,
        fileOperationsProvider = fileOperationsProvider,
        chatMessageActionService = chatMessageActionService,
        viewOnceActions = viewOnceActions,
        chatMessageStream = chatMessageStream,
        localVideoContextStore = localVideoContextStore,
        albumSaver = albumSaver,
        vaultFileSaver = vaultFileSaver,
        sendEvent = ::sendEvent,
        dispatch = ::onAction,
    )

    // ensureThumbnail closes over `this`, resolving `attachmentHandler` at call time
    // — that's fine because attachmentHandler is initialized further down in the same
    // class body and the lambda is only invoked by user-action paths after both are
    // constructed.
    private val messageActionsHandler: MessageActionsHandler = MessageActionsHandler(
        scope = viewModelScope,
        uiState = _uiState,
        messagesUiState = _messagesUiState,
        messageInputTextState = messageInputTextState,
        chatMessageStream = chatMessageStream,
        chatMessageSenderService = chatMessageSenderService,
        chatMessageActionService = chatMessageActionService,
        conversationService = conversationService,
        contactService = contactService,
        fileOperationsProvider = fileOperationsProvider,
        localVideoContextStore = localVideoContextStore,
        shareContentProcessor = shareContentProcessor,
        vCardDescriptorFactory = vCardDescriptorFactory,
        userPreferences = userPreferences,
        sendEvent = ::sendEvent,
        dispatch = ::onAction,
        ensureThumbnail = { f -> attachmentHandler.ensureThumbnail(f) },
        markMomentForShare = { pointer, description, moments -> momentMarkHandler.markForShare(pointer, description, moments) },
    )

    private val attachmentHandler: AttachmentHandler = AttachmentHandler(
        scope = viewModelScope,
        uiState = _uiState,
        messagesUiState = _messagesUiState,
        fileOperationsProvider = fileOperationsProvider,
        cropResultBus = cropResultBus,
        drawResultBus = drawResultBus,
        audioRecorder = audioRecorder,
        audioWaveFormGenerator = audioWaveFormGenerator,
        sendEvent = ::sendEvent,
        dispatch = ::onAction,
        addMessageWithFiles = messageActionsHandler::addMessageWithFiles,
        // Not a bound reference: stickerCreator is initialised below this.
        sendSticker = { conversationId, bytes, contentType ->
            stickerCreator.send(conversationId, bytes, contentType)
        },
    )

    private val momentMarkHandler = MomentMarkHandler(
        scope = viewModelScope,
        messagesUiState = _messagesUiState,
        momentStream = momentStream,
        chatMessageSenderService = chatMessageSenderService,
        chatMessageActionService = chatMessageActionService,
        self = { credentialsManager.getActiveDomain() },
        sendEvent = ::sendEvent,
    )

    private val conversationLifecycleHandler = ConversationLifecycleHandler(
        scope = viewModelScope,
        uiState = _uiState,
        messagesUiState = _messagesUiState,
        conversationService = conversationService,
        conversationStream = conversationStream,
        credentialsManager = credentialsManager,
        reportUrlFor = reportingUrlProvider::reportUrlFor,
        sendEvent = ::sendEvent,
        dispatch = ::onAction,
    )

    private val stickerHandler = StickerHandler(
        scope = viewModelScope,
        messagesUiState = _messagesUiState,
        sendEvent = ::sendEvent,
        addMessageWithFiles = messageActionsHandler::addMessageWithFiles,
        resolveStickerForSend = stickerService::resolveForSend,
        saveStickerBytes = { bytes, contentType, sourceFileId ->
            stickerService.saveSticker(
                bytes = bytes,
                contentType = contentType,
                scope = viewModelScope,
                sourceFileId = sourceFileId,
            )
        },
        deleteSticker = stickerService::deleteSticker,
        getPayloadBytes = chatMessageActionService::getPayloadBytes,
        savedStickers = { stickerStream.stickers.value },
        awaitDriveGranted = ::ensureStickerDriveReady,
    )

    private val stickerCreator = StickerCreator(
        scope = viewModelScope,
        saveSticker = { bytes, contentType ->
            stickerService.saveSticker(bytes = bytes, contentType = contentType, scope = viewModelScope)
        },
        sendSticker = { conversationId, bytes, contentType, normalized ->
            messageActionsHandler.addMessageWithFiles(
                conversationId, "",
                listOf(AttachmentPendingFile.FileImage(
                    id = Uuid.generateV7(),
                    file = platformFileFromPath(writeStickerTempFile(bytes, contentType)),
                    forceSticker = true,
                )),
                prepare = { inputs ->
                    val (ready, readyType) = normalized()
                    if (ready === bytes) inputs else {
                        val path = writeStickerTempFile(ready, readyType)
                        inputs.map { it.copy(filePath = path, contentType = readyType) }
                    }
                },
            )
        },
        sendInfo = { res -> sendEvent(ConversationListUiEvent.ShowInfoMessage(res)) },
        awaitDriveGranted = ::ensureStickerDriveReady,
    )

    private val jumpTargetWaiter = JumpTargetWaiter(
        arrivals = chatDriveArrivals(),
        // Must be the same predicate loadConversationAroundMessage opens with, not a cheaper
        // raw-row check: a row that exists but doesn't map would end the wait and then fail to
        // seed, hanging the jump with no toast and no spinner.
        isMessageLocal = { messageId -> chatMessageStream.getMessage(messageId) != null },
        requestSync = ::requestJumpTargetSync,
        setWaiting = { messageId, waiting ->
            _messagesUiState.update { state ->
                when {
                    waiting -> state.copy(awaitingJumpMessageId = messageId)
                    // Compare-and-clear: a cancelled wait's teardown runs on a later Main
                    // dispatch and must not wipe a newer conversation's pending jump.
                    state.awaitingJumpMessageId == messageId ->
                        state.copy(awaitingJumpMessageId = null)
                    else -> state
                }
            }
        },
        seedWindowAround = { conversationId, messageId ->
            chatMessageStream.loadConversationAroundMessage(conversationId, messageId)
        },
        sendInfo = { res -> sendEvent(ConversationListUiEvent.ShowInfoMessage(res)) },
    )

    /** [onGiveUp] disarms the caller's per-emission scroll retry. */
    private fun CoroutineScope.handleJumpTargetMiss(
        conversationId: Uuid,
        messageId: Uuid,
        trigger: ConversationLoadTrigger,
        onGiveUp: () -> Unit,
    ) {
        if (!shouldWaitForJumpTarget(trigger)) {
            reportJumpTargetUnavailable(conversationId, messageId)
            onGiveUp()
            return
        }
        launch {
            // Contained, not swallowed: this is a child of currentConversationJob, so an
            // exception here (a logout mid-wait makes requireActiveCredentials throw) would
            // cancel the parent and strand the detail pane spinning forever.
            val outcome = try {
                jumpTargetWaiter.awaitJumpTarget(conversationId, messageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = "NotifTap") {
                    "message stage: wait for msg=$messageId failed: ${e.message}"
                }
                JumpTargetOutcome.TimedOut
            }
            if (outcome == JumpTargetOutcome.TimedOut) onGiveUp()
        }
    }

    /** The only two routes by which a chat-drive row reaches `DriveMainIndex`. */
    private fun chatDriveArrivals(): Flow<Unit> {
        val chatDrive = chatTargetDrive.alias
        return eventBus.events
            .filter { event ->
                when (event) {
                    is BackendEvent.DataEvent.BatchReceived -> event.driveId == chatDrive
                    is BackendEvent.DriveEvent.Stopped -> event.driveId == chatDrive
                    else -> false
                }
            }
            .map { }
    }

    /**
     * The header probe is diagnostic only — `getFileHeaderByUid` can't write into
     * `DriveMainIndex`, so it can't satisfy the jump. It distinguishes a client sync gap
     * from a message still sitting in the transit inbox. Only runs on the miss path.
     */
    private suspend fun requestJumpTargetSync(messageId: Uuid) {
        val chatDrive = chatTargetDrive.alias
        runCatching { driveSyncManager?.syncDrive(chatDrive) }.onFailure {
            Logger.w(tag = "NotifTap", throwable = it) {
                "message stage: syncDrive($chatDrive) kick failed for msg=$messageId"
            }
        }
        val serverHasIt = runCatching {
            driveFileProvider.getFileHeaderByUid(chatDrive, messageId) != null
        }
        Logger.i(tag = "NotifTap") {
            "message stage: server header probe msg=$messageId " +
                (serverHasIt.getOrNull()
                    ?.let { "present=$it (${if (it) "client sync gap" else "not in our drive yet — transit/inbox"})" }
                    ?: "failed: ${serverHasIt.exceptionOrNull()?.message}")
        }
    }

    /**
     * Gate the sticker save/create paths: surface the extend-permissions dialog if needed,
     * suspend until the Stickers drive is granted, then register + mount it BEFORE the caller
     * writes — so the upload isn't enqueued to an ungranted/unmounted (unsynced) drive. Instant
     * for an already-activated user ([StickerService.activate] is idempotent); on first use it
     * waits for the user to complete the permission flow.
     */
    private suspend fun ensureStickerDriveReady() {
        stickerPermissionViewModel.recheckPermissions()
        stickerPermissionViewModel.permissionsGranted.first { it }
        stickerService.activate()
    }

    private suspend fun writeStickerTempFile(bytes: ByteArray, contentType: String): String {
        val suffix = when (contentType) {
            "image/jpeg" -> ".jpg"
            "image/webp" -> ".webp"
            "image/gif" -> ".gif"
            else -> ".png"
        }
        return fileOperationsProvider.writeBytesToTempFile(bytes, "sticker_editor_", suffix)
    }

    /** Create-a-sticker chooser state (null = no flow). Observed by ConversationListScreen. */
    val stickerCreateState: StateFlow<StickerCreateState?> = stickerCreator.state

    /**
     * Extend-permissions VM for the optional Stickers drive. Exposed so the host
     * ([ConversationListScreen]) can render the shared [ExtendPermissionDialog] for it,
     * exactly like Moments exposes [MomentsViewModel.momentsExtendPermissionViewModel].
     * The drive is requested via this gate (ask-permission / extend-permissions flow)
     * rather than silently mounted, so a not-yet-granted Stickers drive surfaces the
     * owner-console permission prompt instead of failing.
     */
    val stickerExtendPermissionViewModel: ExtendPermissionViewModel
        get() = stickerPermissionViewModel

    init {
        addCloseable(stickerPermissionViewModel)
        viewModelScope.launch {
            developerPreferences.momentsInChatEnabled.collect { on -> _messagesUiState.update { it.copy(momentsInChat = on) } }
        }
        viewModelScope.launch {
            combine(_uiState.map { it.selectedConversationId }, developerPreferences.momentsInChatEnabled) { id, on ->
                id.takeIf { on }
            }
                .distinctUntilChanged()
                .flatMapLatest { id ->
                    flow<ConversationMoments?> {
                        emit(null)
                        if (id != null) emitAll(momentStream.conversationMomentsFlow(id, credentialsManager.getActiveDomain()))
                    }
                }
                .collect { moments -> _messagesUiState.update { it.copy(moments = moments) } }
        }
        viewModelScope.launch {
            combine(_uiState.map { it.selectedConversationId }, developerPreferences.momentsInChatEnabled) { id, on ->
                id.takeIf { on }
            }
                .distinctUntilChanged()
                .flatMapLatest { id ->
                    if (id == null) return@flatMapLatest flowOf(null)
                    val self = credentialsManager.getActiveDomain()
                    val seenUpTo = conversationStream.conversations
                        .map { data -> data.items.firstOrNull { it.id == id }?.momentsSeenUpTo }
                        .distinctUntilChanged()
                    combine(momentStream.momentsFlow(id, self), seenUpTo) { moments, seen ->
                        moments?.let { momentsStrip(it, seen, self) }
                    }
                }
                .collect { strip -> _messagesUiState.update { it.copy(momentsStrip = strip) } }
        }
        // This view model lives as long as the Chats tab: follow the setting, which Settings → Apps → Chats also writes.
        viewModelScope.launch {
            userPreferences.preferenceState.collect { prefs ->
                _messagesUiState.update {
                    it.copy(sendQuality = prefs.sendQuality(SendQualityApp.Chat), momentSendQuality = prefs.sendQuality(SendQualityApp.Moments))
                }
            }
        }
        optionalDriveActivation?.let { activation ->
            viewModelScope.launch {
                activation.isActivatedFlow(id.homebase.core.config.vaultLabeledDrive)
                    .collect { active -> _uiState.update { it.copy(vaultActive = active) } }
            }
        }

        // The process-global mirror the notification, live-location and draft collectors read is
        // a projection of the selection, never a second write, so the two cannot diverge.
        viewModelScope.launch {
            _uiState.map { it.selectedConversationId }
                .distinctUntilChanged()
                .collect(ActiveConversation::selectConversation)
        }

        // Once the Stickers drive is authorized (the user completed the extend-permissions
        // flow, or it was already granted), delegate activation to StickerService — it
        // registers + mounts the drive (idempotently) and cold-loads the tray. This VM owns
        // the sticker permission UI but does no mounting itself; on subsequent app starts the
        // registered drive is auto-mounted by AuthConnectionCoordinator's login pre-mount loop.
        viewModelScope.launch {
            stickerPermissionViewModel.permissionsGranted
                .filter { it }
                .collect { stickerService.activate() }
        }

        viewModelScope.launch {
            effectiveOwnerSessionFlow(
                live = ownerSessionRepository.user,
                credentials = credentialsManager.credentialsFlow,
            ).collect { session ->
                _uiState.update { it.copy(ownerSession = session) }
                _messagesUiState.update { it.copy(ownerSession = session) }
            }
        }

        // Track live-share state against the open conversation and globally. FULL coverage
        // hides the bubbles' "share live location" offers (starting a share that's already
        // running is confusing, and a second tap would create a duplicate live message — #966
        // follow-up). ANY coverage + the global value drive the purple sharing pins in the
        // conversation and chat-list top bars (#816). The same pins also light for INCOMING shares
        // (someone sharing with ME), derived from live-relay freshness over the receive store's
        // positions (#1012). No ticker here: the pin/bubble composables derive visibility from
        // `now < untilMs` with their own exact-deadline tickers.
        viewModelScope.launch {
            combine(
                ActiveConversation.conversation,
                liveLocationShareService.recipients,
                liveLocationReceiveStore.positions,
            ) { conversationId, roster, positions -> Triple(conversationId, roster, positions) }
                .collectLatest { (conversationId, roster, positions) ->
                    val nowMs = Clock.System.now().toEpochMilliseconds()
                    _uiState.update {
                        it.copy(liveSharePinAnyUntilMs = globalLiveSharePinUntilMs(roster, positions, nowMs))
                    }
                    var fullUntilMs: Long? = null
                    var pinUntilMs: Long? = null
                    conversationId?.let { id ->
                        // positions re-emits per relay packet during an incoming stream, so this
                        // re-resolves per packet. Normally an in-memory lookup; the placeholder-row
                        // fallback (#934) hits the DB — the slow-path log below is the evidence
                        // gate for whether per-conversation caching is ever worth it (#1012 review).
                        val (recipients, took) = measureTimedValue {
                            runCatching {
                                conversationStream.getRecipients(id, emptyList(), null)
                            }.getOrDefault(emptyList())
                        }
                        if (took.inWholeMilliseconds >= 5) {
                            Logger.i(tag = "LiveRelay") {
                                "pin getRecipients slow conv=$id took=${took.inWholeMilliseconds}ms " +
                                    "(re-runs per relay packet — cache if this recurs)"
                            }
                        }
                        fullUntilMs = liveShareCoverageUntilMs(roster, recipients.map { it.domainName }, nowMs)
                        pinUntilMs = conversationLiveSharePinUntilMs(roster, positions, recipients, nowMs)
                    }
                    _messagesUiState.update {
                        it.copy(
                            ownLiveShareUntilMs = fullUntilMs,
                            liveSharePinInConversationUntilMs = pinUntilMs,
                        )
                    }
                }
        }

        // Post-create preflight collector. CreateConversationGroupViewModel emits the
        // newly-created conversation id to the bus; we run a best-effort introduction
        // preflight and, if any recipient is non-Ready, surface the
        // IntroducePreflight dialog. Best-effort — preflight failure logs and
        // returns null, so the user simply doesn't see a dialog (introductions
        // already fired silently at create time via trySendIntroductions).
        //
        // The bus is a StateFlow so a value emitted before this VM existed (mobile
        // single-pane: the create-group screen is up while this VM hasn't been
        // constructed yet) is observed the moment we start collecting. We
        // explicitly call consume(id) after handling so the same value isn't
        // re-processed on a subsequent collector restart (e.g. config change).
        //
        // Overlay is shown during the preflight call so the user gets visible
        // feedback that something is happening on the freshly-created conversation
        // — without it the brief delay before the dialog feels like the app stuck.
        viewModelScope.launch {
            postCreateIntroductionPreflightBus.pending
                .filterNotNull()
                .collect { conversationId ->
                    _uiState.update { it.copy(inFlightOperationLabel = MR.string.chat_introduce_preflight_in_progress) }
                    try {
                        val preflight = conversationService.previewIntroduceEveryone(conversationId)
                        _uiState.update { it.copy(inFlightOperationLabel = null) }
                        if (preflight != null && !preflight.allReady) {
                            val defaultMessage =
                                "${_uiState.value.ownerSession?.displayName ?: "Unknown"} has added you to group chat"
                            _uiState.update {
                                it.copy(
                                    uiDialog = ConversationListUiDialog.IntroducePreflight(
                                        conversationId = conversationId,
                                        message = defaultMessage,
                                        result = preflight,
                                    )
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Logger.w(throwable = e, tag = "ConversationListViewModel") {
                            "post-create preflight failed for $conversationId: ${e.message}"
                        }
                        _uiState.update { it.copy(inFlightOperationLabel = null) }
                    } finally {
                        // Always consume — even on null/all-ready/error paths — so the
                        // same id isn't re-processed if the collector restarts.
                        postCreateIntroductionPreflightBus.consume(conversationId)
                    }
                }
        }

        viewModelScope.launch {
            val vmInitMark = TimeSource.Monotonic.markNow()
            Logger.i(tag = "ConvListPerf") {
                "main list pipeline: launch body entered at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
            }
            contactService.start()
            conversationStream.start()
            connectionService.start()
            connectionRequestService.start()

            val connectionStatusFlow = combine(
                connectionService.connections,
                connectionRequestService.incomingRequests,
                connectionRequestService.outgoingRequests,
                connectionRequestService.isLoaded,
            ) { connections, incoming, outgoing, requestsLoaded ->
                ConnectionStatusContext(
                    connectionMap = connections.map,
                    incomingSenders = incoming.map { it.senderOdinId }.toSet(),
                    outgoingRecipients = outgoing.map { it.recipientOdinId }.toSet(),
                    // Only claim the status is "known" once both sources have produced
                    // at least one snapshot (either from the cache or from the network).
                    statusKnown = connections.isLoaded && requestsLoaded,
                )
            }.distinctUntilChanged()

            viewModelScope.launch {
                conversationStream.conversations.first { it.dataReady }
                Logger.i(tag = "ConvListPerf") {
                    "combineSource firstEmit=conversations(dataReady) at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
                }
            }
            viewModelScope.launch {
                contactService.contacts.first { it.isNotEmpty() }
                Logger.i(tag = "ConvListPerf") {
                    "combineSource firstEmit=contacts(nonEmpty) at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
                }
            }
            viewModelScope.launch {
                ownerSessionRepository.user.first { it != null }
                Logger.i(tag = "ConvListPerf") {
                    "combineSource firstEmit=ownerSession(nonNull) at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
                }
            }
            viewModelScope.launch {
                connectionStatusFlow.first { it.statusKnown }
                Logger.i(tag = "ConvListPerf") {
                    "combineSource firstEmit=connectionStatus(known) at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
                }
            }

            Logger.i(tag = "ConvListPerf") {
                "main list pipeline: reaching combine.collect setup at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit"
            }
            var firstCombineEval = true
            val listDebounce = ConversationListDebounce()
            combine(
                conversationStream.conversations,
                contactService.contacts,
                ownerSessionRepository.user,
                credentialsManager.credentialsFlow,
                connectionStatusFlow,
            ) { conversationState, contacts, ownerSession, credentials, connectionCtx ->

                // Synthesize a minimal OwnerSession from the active credentials
                // when the live session hasn't loaded yet. credentialsFlow is
                // set synchronously at login/restore, so this fills the gap
                // before OwnerSessionRepository.load() has run — the enricher
                // never has to deal with a null session.
                val effectiveSession = synthesizeOwnerSession(ownerSession, credentials)
                if (firstCombineEval) {
                    firstCombineEval = false
                    Logger.i(tag = "ConvListPerf") {
                        "main list pipeline: combine first eval at ${vmInitMark.elapsedNow().inWholeMilliseconds}ms from vmInit " +
                            "ownerSession=${ownerSession != null} credentials=${credentials != null} " +
                            "effectiveSession=${effectiveSession != null} dataReady=${conversationState.dataReady} items=${conversationState.items.size}"
                    }
                }
                if (effectiveSession == null) return@combine Pair(false, emptyList())

                val contactMap = contacts.associateBy { it.odinId }

                Pair(conversationState.dataReady, conversationState.items.map {
                    enricher.enrich(
                        convo = it,
                        contactMap = contactMap,
                        ownerSession = effectiveSession,
                        connectionMap = connectionCtx.connectionMap,
                        incomingRequestSenders = connectionCtx.incomingSenders,
                        outgoingRequestRecipients = connectionCtx.outgoingRecipients,
                        connectionStatusKnown = connectionCtx.statusKnown,
                    )
                })
            }.debounce { (dataReady, _) ->
                // Leading-edge debounce: render the FIRST ready list immediately, then
                // coalesce the burst that follows. The cached conversations + a
                // credentials-synthesized session make a complete list available within
                // a few ms of vmInit, but the combine's sources (ownerSession,
                // connectionStatusFlow) keep re-emitting all through the auth/connect
                // lifecycle. A flat debounce(50) never sees 50ms of quiet during that
                // storm, so it withheld the ready list for ~half a second until the
                // connection settled ("blocked until it goes green"). See
                // [ConversationListDebounce] / ConversationListDebounceTest.
                listDebounce.timeoutMillisFor(dataReady)
            }.collect { (dataReady: Boolean, enriched: List<EnrichedConversationUiModel>) ->
                Logger.i(tag = "ConversationListViewModel") {
                    "conversationStream emit: dataReady=$dataReady enrichedCount=${enriched.size}"
                }
                if (dataReady) {
                    _uiState.update {
                        it.copy(
                            activeConversations = enriched
                                .sortedByDescending { conversation -> conversation.conversation.latestMessageTimestamp }
                                .toPersistentList()
                        )
                    }
                    updateListContent()
                    refreshLiveMention()
                } else if (uiState.value.conversationsContent is ConversationListContentState.Empty) {
                    _uiState.update { it.copy(conversationsContent = ConversationListContentState.Loading) }
                }
            }
        }

        viewModelScope.launch {
            // Per-conversation composer draft (#1122). One collector owns the whole
            // lifecycle: on the active conversation changing it persists the
            // outgoing thread's draft and restores the incoming one; while a
            // conversation is open it debounce-saves edits to that thread's
            // owner-private, cross-device-synced `localAppData` draft. collectLatest
            // cancels the inner edit-watcher when the active conversation changes.
            var previous: Uuid? = null
            ActiveConversation.conversation.collectLatest { current ->
                // Leaving `previous`: capture whatever is in the composer now (still
                // its text — the restore of `current` below hasn't run yet). Skip
                // while an edit is in progress: edit mode hijacks the same composer,
                // and its text is not the conversation's draft.
                previous?.let { flushDraft(it) }
                previous = current
                if (current == null) {
                    messageInputTextState.clear()
                    return@collectLatest
                }
                // Entering `current`: restore its saved draft (byte-faithful).
                val draft = conversationService.readDraft(current)
                messageInputTextState.applyMarkDownContent(draft ?: "")
                // Persist edits to THIS conversation. debounce, deliberately not a
                // periodic sample: every save is a DB read-modify-write plus an
                // outbox push to the server, and a draft only has value if the
                // message is *abandoned*. Someone who types straight through and
                // hits send wants zero draft writes — a sample would bill them one
                // network call every DRAFT_IDLE_MS for a draft that's deleted
                // seconds later. A pause is the abandonment signal, so debounce is
                // the operator that matches what a draft is for. The
                // typed-continuously-then-killed case is covered by the ON_STOP
                // flush (FlushDraft), not by ticking. drop(1) skips the
                // just-restored value so it can't echo straight back out.
                snapshotFlow { messageInputTextState.annotatedString }
                    .drop(1)
                    .debounce(DRAFT_IDLE_MS)
                    .collect { flushDraft(current) }
            }
        }

        viewModelScope.launch {
            // The note-to-self bootstrap needs *credentials*, not just a renderable
            // list. `dataReady` can fire from cached conversations + a synthesized
            // session (see the leading-edge debounce note above) before
            // CredentialsManager has its active credentials — and the first thing
            // ensureNoteToSelfExists() does is requireActiveDomain(), which throws
            // "No active credentials set" in that window. An empty/just-wiped DB (e.g.
            // a legacy install landing on a fresh odin-2.db, or the stale-schema
            // self-heal) makes the cached list resolve faster, widening that window.
            //
            // This launch runs on the bare viewModelScope (no CoroutineExceptionHandler),
            // so an uncaught throw here reaches the global crash handler and kills the
            // app right as the overview appears. Gate on credentials so we don't run too
            // early, and contain any residual failure — this is a best-effort bootstrap
            // that is retried on every launch, never worth crashing over.
            conversationStream.conversations.first { it.dataReady }
            credentialsManager.credentialsFlow.first { it != null }
            try {
                conversationService.ensureNoteToSelfExists()
            } catch (e: Throwable) {
                Logger.w(tag = TAG, throwable = e) {
                    "ensureNoteToSelfExists failed; will retry on next launch"
                }
            }
        }

        // Listen for search query changes
        viewModelScope.launch {
            snapshotFlow { conversationSearchTextState.text.toString() }.debounce(300)
                .collectLatest {
                    if (uiState.value.conversationsContent is ConversationListContentState.Items
                        || uiState.value.conversationsContent is ConversationListContentState.EmptySearch
                    ) {
                        updateListContent()
                    }
                }
        }

        // Listen for message search query changes
        viewModelScope.launch {
            snapshotFlow { messagesSearchTextState.text.toString() }.debounce(200)
                .collectLatest { query ->
                    updateMessageSearchResults(query)
                }
        }

        // Track upload progress via outbox and payload bundling events
        viewModelScope.launch {
            eventBus.progress.filterIsInstance<BackendEvent.PayloadBundlingEvent.Video.PhaseProgress>()
                .collect { event ->
                    _messagesUiState.update { state ->
                        val next = processingStatus(state.uploadProgress[event.uniqueId], event.phase, event.progress) ?: return@update state
                        state.copy(uploadProgress = (state.uploadProgress + (event.uniqueId to next)).toPersistentMap())
                    }
                }
        }

        viewModelScope.launch {
            eventBus.progress.filterIsInstance<BackendEvent.OutboxEvent.ItemProgress>()
                .collect { event ->
                    // A header-only update (editing a caption) still streams a
                    // multipart body, so it reports byte progress — but no media is
                    // moving. Reacting to it scrimmed the photo and parked it on
                    // "Finalizing…" for the whole round-trip (#1155).
                    if (!event.isCreate) return@collect
                    _messagesUiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Uploading(
                                event.progress / 100f
                            ))).toPersistentMap()
                        )
                    }
                }
        }

        // Once the message is durably queued in the outbox, leave the
        // "Preparing…" state — local prep is done, the network handoff is
        // the only thing left. Show the generic "Sending…" spinner until
        // the upload reports progress or completes. Every video of the
        // message was processed before it was queued; don't move backwards
        // from Uploading/Completed if those somehow arrive first.
        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemEnqueued }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemEnqueued
                    _messagesUiState.update { state ->
                        val current = state.uploadProgress[event.uniqueId]
                        if (current is UploadStatus.Preparing || current is UploadStatus.Processing) {
                            state.copy(
                                uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Sending)).toPersistentMap()
                            )
                        } else state
                    }
                }
        }

        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemCompleted }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemCompleted
                    // Completed is the tail of a progression already on screen, never
                    // its start. Without this an edit — which shows no progress at all
                    // now — would still flash the scrim for 800ms on completion (#1155).
                    if (_messagesUiState.value.uploadProgress[event.uniqueId] == null) return@collect
                    viewModelScope.launch {
                        _messagesUiState.update { state ->
                            state.copy(
                                uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Completed)).toPersistentMap()
                            )
                        }
                        delay(800)
                        _messagesUiState.update { state ->
                            state.copy(
                                uploadProgress = (state.uploadProgress - event.uniqueId).toPersistentMap()
                            )
                        }
                        // Keep the local video thumbnail for the rest of the session so the
                        // bubble never swaps to HomebaseImage (avoids progressive load + resize).
                    }
                }
        }

        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemFailed }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemFailed
                    _messagesUiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress - event.uniqueId).toPersistentMap()
                        )
                    }
                    localVideoContextStore.remove(event.uniqueId)
                }
        }

        viewModelScope.launch {
            contactService.savedContactIdentities.collect { identities ->
                _messagesUiState.update { it.copy(savedContactIdentities = identities) }
            }
        }

        // Projected here, not in composition: contactService.contacts re-emits on connection-status
        // churn, which the names do not read, and a snapshot read inside ConversationContent would
        // recompose the whole screen on every one of those.
        viewModelScope.launch {
            combine(
                contactService.contacts,
                effectiveOwnerSessionFlow(
                    live = ownerSessionRepository.user,
                    credentials = credentialsManager.credentialsFlow,
                ),
            ) { contacts, session -> mentionNamesOf(contacts, session) }
                .distinctUntilChanged()
                .collect { names ->
                    _messagesUiState.update { it.copy(mentionNames = names) }
                }
        }

        viewModelScope.launch {
            ownerAvatarStatus.state.collectLatest { avatar ->
                _uiState.update {
                    it.copy(
                        connectionStatus = avatar.connectionStatus,
                        driveIsSyncing = avatar.driveIsSyncing,
                        hasDriveError = avatar.hasDriveError,
                    )
                }
                // Drives the media upload overlay's online-only "Sending" spinner (#948).
                _messagesUiState.update { it.copy(isConnected = avatar.connectionStatus == AppConnectionStatus.Connected) }
            }
        }

        viewModelScope.launch {
            conversationStream.conversations
                .map { it.initialSyncFailed }
                .distinctUntilChanged()
                .collect { failed -> _uiState.update { it.copy(initialSyncFailed = failed) } }
        }

        // Deferred notification-tap resolution. NotificationService sets a
        // PendingNotificationTap(conversationId, messageId) when the push
        // payload carries both ids. If the conversation hasn't synced yet,
        // conversationStream.conversations will re-emit as soon as drive
        // sync lands it — this collector picks that up and fires
        // selectConversation once. A user-initiated tap on a different
        // conversation (onAction.ConversationClicked) clears the pending
        // tap so a stale notification can't yank them away.
        //
        // Note on combine first-emit semantics: combine fires immediately on
        // collect with the current values of both upstream flows. If a tap is
        // already pending AND the conversation is already in the list when
        // CLVM is created (returning user, instant cold-load), selectConversation
        // fires during VM init. That's intentional — it's the right behavior —
        // but worth knowing when reading a stack trace.
        // Monotonic mark stamped the moment a notification tap is first observed (by
        // whichever of the two collectors below sees it first), so every NotifTap log can
        // report elapsed-since-tap — pinning where a notification-tap delay lives:
        // resolution (convo not in items yet), fast-path DB load, message fetch, or
        // detail-pane render. Both collectors run on viewModelScope (Main), so a plain var
        // is safe.
        var notifTapMark: kotlin.time.TimeMark? = null

        viewModelScope.launch {
            combine(
                pendingNotificationTap.state,
                conversationStream.conversations,
            ) { tap, convos -> tap to convos }
                .collect { (tap, convosState) ->
                    if (tap != null && notifTapMark == null) {
                        notifTapMark = TimeSource.Monotonic.markNow()
                    }
                    val resolved = resolveNotificationTap(
                        tap = tap,
                        conversationIds = convosState.items.map { it.id }.toSet(),
                    ) ?: return@collect
                    Logger.i(tag = "NotifTap") {
                        "resolved convo=${resolved.conversationId} msg=${resolved.messageId} " +
                            "sinceTap=${notifTapMark?.elapsedNow()?.inWholeMilliseconds ?: -1}ms itemsAtResolve=${convosState.items.size}"
                    }
                    notifTapMark = null
                    selectConversation(
                        conversationId = resolved.conversationId,
                        messageId = resolved.messageId,
                        scrollToBottom = true,
                        trigger = ConversationLoadTrigger.NotificationResolved,
                    )
                    pendingNotificationTap.clearIfMatches(resolved.conversationId)
                }
        }

        // Fast-path: when a notification tap arrives, kick a direct DB
        // lookup for the target conversation off the Main dispatcher.
        // ConversationStream.loadConversation runs one
        // selectHomebaseFileByUnique against DriveMainIndex; if the file
        // is in the local DB (which it usually is — the background sync
        // that delivered the push wrote it), insertNewConversation /
        // updateConversation mutates _conversations.items, which re-emits
        // the StateFlow and lets the deferred resolver above fire
        // immediately. Without this kick, the resolver waits for the
        // full ConversationStream.start() enrichment pipeline (or, on a
        // warm VM, for the next sync batch) — which is what made
        // notification taps feel like they were gated on the drive-sync
        // spinner. ioDispatcher so the kick can't be queued behind
        // enrichAllConversationsWithUnreadCounts on Main.
        viewModelScope.launch {
            pendingNotificationTap.state.collect { tap ->
                if (tap == null) return@collect
                if (notifTapMark == null) notifTapMark = TimeSource.Monotonic.markNow()
                val convoId = tap.conversationId
                val alreadyLoaded = conversationStream.conversations.value.items
                    .any { it.id == convoId }
                Logger.i(tag = "NotifTap") {
                    "fast-path: tap convo=$convoId msg=${tap.messageId} alreadyInItems=$alreadyLoaded " +
                        "sinceTap=${notifTapMark?.elapsedNow()?.inWholeMilliseconds ?: -1}ms"
                }
                if (alreadyLoaded) return@collect
                launch(ioDispatcher) {
                    val mark = TimeSource.Monotonic.markNow()
                    conversationStream.loadConversation(convoId)
                    val nowInItems = conversationStream.conversations.value.items.any { it.id == convoId }
                    Logger.i(tag = "NotifTap") {
                        "fast-path: loadConversation($convoId) took=${mark.elapsedNow().inWholeMilliseconds}ms " +
                            "nowInItems=$nowInItems"
                    }
                }
            }
        }
    }

    override fun onCleared() {
        // PendingNotificationTap is a Koin singleton — clearing it from this per-VM
        // hook is intentional: when CLVM is destroyed (config change, navigation
        // away, process-recovery), an unresolved tap from THIS session must not
        // auto-resolve in the next CLVM instance and yank the user somewhere
        // unexpected.
        pendingNotificationTap.clear()
        super.onCleared()
    }

    fun selectConversation(
        conversationId: Uuid,
        messageId: Uuid? = null,
        scrollToBottom: Boolean = false,
        trigger: ConversationLoadTrigger = ConversationLoadTrigger.Navigation
    ) {
        Logger.i(tag = "ConversationListViewModel") {
            "selectConversation id=$conversationId scrollToBottom=$scrollToBottom trigger=$trigger"
        }
        // Check for pending shared content (from iOS share extension or other handoff).
        // Pass the trigger: only a ShareIntent-caused open consumes the descriptor, so a
        // leftover share can't be auto-re-sent by an ordinary open or a notification tap.
        viewModelScope.launch {
            messageActionsHandler.processPendingSharedContent(conversationId, trigger)
        }

        loadMessagesForConversation(conversationId, messageId, scrollToBottom, trigger)
    }

    /**
     * Opens (creating if needed) the 1:1 conversation with the identity on a contact card, the
     * same call the contact book's Message action makes. Stays inside this VM rather than routing
     * out through AppNavHost: the user is already on ChatList, and [selectConversation] is what
     * that round trip ends in anyway — the detail pane swaps itself off selectedConversationId.
     */
    private fun messageIdentity(odinId: String) {
        val identity = runCatching { OdinId(odinId.trim()) }.getOrNull() ?: return
        viewModelScope.launch {
            val conversationId = try {
                conversationService.oneOnOneConversationId(identity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") {
                    "messageIdentity failed for ${identity.domainName}"
                }
                sendEvent(ShowErrorMessage(MR.string.contactbook_error_message))
                return@launch
            }
            selectConversation(conversationId)
        }
    }

    /**
     * Set/clear the live-share window on a location message by editing its header descriptor
     * ([LocationPreviewDescriptor.liveShareUntilMs]). Only applies to new-format (typed) location
     * messages; a no-op otherwise.
     */
    private suspend fun updateLocationLiveShare(messageId: Uuid, untilMs: Long) {
        val msg = chatMessageStream.getMessage(messageId) ?: return
        val descriptor = (msg.messageContent as? MessageContent.Location)?.descriptor ?: return
        val updated = descriptor.copy(liveShareUntilMs = untilMs)
        runCatching {
            chatMessageSenderService.updateMessage(
                messageId = messageId,
                versionTag = msg.versionTag,
                content = MessageContentParser.serialize(MessageContent.Location(updated)),
            )
        }.onFailure { Logger.e(throwable = it, tag = "LiveRelay") { "live-share update failed" } }
    }

    private fun sendFileTo(recipient: RecipientModel) {
        val file = _uiState.value.uiDialog as? ConversationListUiDialog.SendFile ?: return
        dialogClosed()
        viewModelScope.launch {
            try {
                val conversationId = messageActionsHandler.conversationIdFor(recipient)
                // The composer's editor outlives a switch of chat, and adding to it would send the file to its chat.
                val editor = _messagesUiState.value.fullScreenOverlay as? FullScreenOverlay.AttachmentData
                if (editor != null && editor.conversationId != conversationId) {
                    discardSentFile(file.path)
                    sendEvent(ShowErrorMessage(MR.string.chat_error_send_file_editor_open, editor.conversationTitle))
                    return@launch
                }
                selectConversation(conversationId)
                // A contact's chat created just now joins the list a moment later, and attaching needs it there.
                withTimeoutOrNull(NEW_CHAT_WAIT) { _uiState.first { state -> state.activeConversations.any { it.conversation.id == conversationId } } }
                    ?: error("chat $conversationId never listed")
                attachmentHandler.handleAttachPlatformFile(ConversationListUiAction.AttachPlatformFile(conversationId, listOf(platformFileFromPath(file.path))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = "ConversationListViewModel") { "couldn't send ${file.name} to a chat" }
                discardSentFile(file.path)
                sendEvent(ShowErrorMessage(MR.string.chat_error_send_file, e.message ?: ""))
            }
        }
    }

    private fun discardSentFile(path: String) {
        fileOperationsProvider.deleteTempFile(path)
    }

    fun dialogClosed() {
        _uiState.update { it.copy(uiDialog = null) }
    }

    /**
     * Persist whatever is in the composer right now as [conversationId]'s draft
     * (#1122). No-op while an edit is in progress: edit mode hijacks the same
     * composer, and its text is not the conversation's draft.
     */
    private suspend fun flushDraft(conversationId: Uuid) {
        if (_messagesUiState.value.isEditingMessageId != null) return
        conversationService.updateLocalDraft(conversationId, messageInputTextState.toMessageMarkdown())
    }

    fun onAction(action: ConversationListUiAction) {
        if (action.changesEditorSetOf()?.let { it in _messagesUiState.value.sharingMomentIn } == true) return
        when (action) {
            is ConversationListUiAction.RetryInitialSync -> retryInitialSync()

            // Belt-and-braces draft save (#1122): the thread's lifecycle owner is
            // stopping — the user navigated away, or the app went to background and
            // the OS may kill the process before anything else runs. Keyed off the
            // live ActiveConversation, so it's a no-op once the thread has already
            // been left (the collector saved and cleared the composer by then).
            is ConversationListUiAction.FlushDraft -> {
                ActiveConversation.conversation.value?.let {
                    viewModelScope.launch { flushDraft(it) }
                }
            }

            is ConversationListUiAction.ConversationClicked -> {
                // User explicitly picked a conversation — drop any pending
                // notification tap so a late-arriving sync can't yank them
                // to a different one.
                pendingNotificationTap.clear()
                loadMessagesForConversation(
                    action.conversationId,
                    action.messageId,
                    trigger = ConversationLoadTrigger.Navigation,
                )
            }

            is ConversationListUiAction.BackClicked -> {
                sendEvent(NavigateBack)
            }

            is ConversationListUiAction.SearchClicked -> {
                _uiState.update { it.copy(isSearchActive = true) }
            }

            is ConversationListUiAction.OpenLiveLocationMap -> {
                sendEvent(ConversationListUiEvent.NavigateToLiveLocationMap)
            }

            is ConversationListUiAction.OpenShareLocation -> {
                sendEvent(ConversationListUiEvent.NavigateToShareLocation(action.conversationId.toString()))
            }

            is ConversationListUiAction.OpenShareContact -> {
                sendEvent(ConversationListUiEvent.NavigateToShareContact(action.conversationId.toString()))
            }

            is ConversationListUiAction.OpenLocationSetup -> {
                sendEvent(ConversationListUiEvent.NavigateToLocationSetup)
            }

            // Live share has two linked halves: the synced *declaration* (the message's
            // liveShareUntilMs header descriptor — Location is a raw-header typed kind, so
            // updateMessage(content = descriptorJson) sets it and syncs to both sides) AND the local
            // *relay* roster that actually streams GPS. Both use the SAME absolute end-time so stop can
            // later remove exactly this share's {recipient, end-time} roster entries.
            is ConversationListUiAction.StartLiveLocationShare -> viewModelScope.launch {
                // Guard: a live share is pointless if location can't actually capture GPS (add-on not
                // set up / permission not granted) — prompt the user to set it up instead of silently
                // broadcasting nothing.
                if (!liveShareReadiness.isReady()) {
                    _uiState.update { it.copy(uiDialog = ConversationListUiDialog.EnableLocationForShare) }
                    return@launch
                }
                val untilMs = liveShareEndTimeMs(Clock.System.now().toEpochMilliseconds(), action.durationMs)
                val msg = chatMessageStream.getMessage(action.messageId) ?: return@launch
                val recipients = conversationStream.getRecipients(msg.conversationId, emptyList(), null)
                updateLocationLiveShare(action.messageId, untilMs) // synced declaration → bubbles flip LIVE
                liveLocationShareService.start(recipients, untilMs) // local relay → GPS arms + streams
            }

            is ConversationListUiAction.StopLiveLocationShare -> viewModelScope.launch {
                val msg = chatMessageStream.getMessage(action.messageId) ?: return@launch
                // The share's end-time off the descriptor BEFORE we overwrite it — the key that targets
                // just this share's roster entries, leaving any other live share running.
                val untilMs = (msg.messageContent as? MessageContent.Location)?.descriptor?.liveShareUntilMs
                val recipients = conversationStream.getRecipients(msg.conversationId, emptyList(), null)
                if (untilMs != null) liveLocationShareService.stop(recipients, untilMs)
                updateLocationLiveShare(action.messageId, Clock.System.now().toEpochMilliseconds())
            }

            // Share back from someone ELSE's location bubble (#966). Their message is never
            // touched (liveShareUntilMs is only ever written on the sharer's own message) —
            // shareLiveLocationBack sends a NEW lightweight live message of our own and starts
            // the relay; see its doc for the mirror-the-sender's-window semantics.
            is ConversationListUiAction.ShareLiveLocationBack -> viewModelScope.launch {
                if (!liveShareReadiness.isReady()) {
                    _uiState.update { it.copy(uiDialog = ConversationListUiDialog.EnableLocationForShare) }
                    return@launch
                }
                val msg = chatMessageStream.getMessage(action.messageId) ?: return@launch
                val recipients = conversationStream.getRecipients(msg.conversationId, emptyList(), null)
                val result = shareLiveLocationBack(
                    durationMs = action.durationMs,
                    senderLiveShareUntilMs =
                        (msg.messageContent as? MessageContent.Location)?.descriptor?.liveShareUntilMs,
                    nowMs = Clock.System.now().toEpochMilliseconds(),
                    getFix = { locationService.requestLatestGps(GpsRequestReason.LiveMap) },
                    send = { descriptor ->
                        chatMessageSenderService.sendNewTypedMessage(
                            messageUniqueId = Uuid.random(),
                            conversationId = msg.conversationId,
                            content = MessageContent.Location(descriptor),
                            previousMessageUniqueId = null,
                        )
                    },
                    startRelay = { untilMs -> liveLocationShareService.start(recipients, untilMs) },
                )
                when (result) {
                    ShareBackResult.Expired -> sendEvent(ShowInfoMessage(MR.string.live_share_ended))
                    ShareBackResult.NoFix -> sendEvent(ShowInfoMessage(MR.string.chat_location_unavailable))
                    ShareBackResult.Sent -> Unit
                }
            }

            is ConversationListUiAction.SearchBackClicked -> {
                _uiState.update { it.copy(isSearchActive = false) }
            }

            is ConversationListUiAction.SearchMessagesClicked -> {
                _messagesUiState.update { it.copy(isSearchActive = true) }
            }

            is ConversationListUiAction.SearchMessagesBackClicked -> {
                _messagesUiState.update {
                    it.copy(
                        isSearchActive = false,
                        searchQuery = "",
                        searchResultMessageIds = emptyList(),
                        currentSearchResultIndex = -1,
                    )
                }
            }

            is ConversationListUiAction.SearchMessagesNavigateNext -> {
                val state = _messagesUiState.value
                val size = state.searchResultMessageIds.size
                if (size > 0 && state.currentSearchResultIndex < size - 1) {
                    _messagesUiState.update {
                        it.copy(currentSearchResultIndex = it.currentSearchResultIndex + 1)
                    }
                }
            }

            is ConversationListUiAction.SearchMessagesNavigatePrevious -> {
                val state = _messagesUiState.value
                if (state.currentSearchResultIndex > 0) {
                    _messagesUiState.update {
                        it.copy(currentSearchResultIndex = it.currentSearchResultIndex - 1)
                    }
                }
            }

            is ConversationListUiAction.NewConversationClicked -> {
                sendEvent(NavigateToNewConversation)
            }

            is ConversationListUiAction.SnapshotListTop -> snapshotListTop()

            is ConversationListUiAction.ClearSelection -> {
                currentConversationJob?.cancel()
                // Drop the frozen unread boundary so re-entering recomputes it from
                // the (now advanced) lastRead — a fully-read conversation then shows
                // no separator on the next open.
                _uiState.value.selectedConversationId?.let {
                    frozenUnreadBoundary.remove(it)
                    mentionCursor.remove(it)
                }
                mentionCountAtRefresh = null
                _uiState.update { it.copy(selectedConversationId = null) }
                _messagesUiState.update {
                    it.closeMediaViewer().copy(
                        nextMention = null,
                        messages = persistentListOf(),
                        agentUiReplies = persistentListOf(),
                        isLoadingMessages = false,
                        pinnedMessages = persistentListOf(),
                        currentPinIndex = 0,
                    )
                }
            }

            is ConversationListUiAction.FilterByUnreadClicked -> {
                _uiState.update { it.copy(filterByUnread = true) }
                updateListContent()
            }

            is ConversationListUiAction.ClearFilterByUnreadClicked -> {
                _uiState.update { it.copy(filterByUnread = false) }
                updateListContent()
            }

            is ConversationListUiAction.SendMessage -> messageActionsHandler.handleSendMessage(action)

            is ConversationListUiAction.SaveScrollPosition -> {
                // Pane resolves the visible-window index to a message anchor
                // before dispatch. A null anchor means the visible window had
                // nothing resolvable (empty list, all-non-message rows) — skip
                // the write rather than overwrite the previous good anchor.
                //
                // No in-memory _messagesUiState update either: scrollPosition
                // in MessageListUiState is only consumed when (a) priming the
                // LazyListState on conversation switch (re-read from prefs
                // there) or (b) honouring a programmatic triggerScroll.
                // Neither benefits from the user-scroll debounce — and
                // writing it here would cause a needless recomposition every
                // 300 ms while the user is reading.
                val anchor = action.anchorMessageId
                if (anchor != null) {
                    viewModelScope.launch {
                        userPreferences.setConversationScrollAnchor(
                            action.conversationId.toString(), anchor
                        )
                        userPreferences.setConversationScrollOffset(
                            action.conversationId.toString(),
                            action.firstVisibleItemScrollOffset
                        )
                    }
                }
            }

            is ConversationListUiAction.ClearScrollTrigger -> {
                _messagesUiState.update {
                    it.copy(
                        scrollPosition = it.scrollPosition?.copy(triggerScroll = false)
                    )
                }
            }

            is ConversationListUiAction.EditMessage -> messageActionsHandler.handleEditMessage(action)

            is ConversationListUiAction.EditMessageSave -> messageActionsHandler.handleEditMessageSave()

            is ConversationListUiAction.CancelEditMessage -> messageActionsHandler.handleCancelEditMessage()

            is ConversationListUiAction.DeleteMessage -> messageActionsHandler.handleDeleteMessage(action)

            is ConversationListUiAction.ShareMedia -> mediaDownloadHandler.handleShareMedia(action)

            is ConversationListUiAction.SaveMediaToVault -> mediaDownloadHandler.handleSaveMediaToVault(action)

            is ConversationListUiAction.CopyImage -> mediaDownloadHandler.handleCopyImage(action)

            is ConversationListUiAction.ShareMessage -> mediaDownloadHandler.handleShareMessage(action)

            is ConversationListUiAction.DownloadMedia -> mediaDownloadHandler.handleDownloadMedia(action)

            is ConversationListUiAction.DownloadVideoMedia -> mediaDownloadHandler.handleDownloadVideoMedia(action)

            is ConversationListUiAction.DecryptFile -> mediaDownloadHandler.handleDecryptFile(action)

            is ConversationListUiAction.JumpToNextMention -> {
                _messagesUiState.value.nextMention?.let { target ->
                    advancePastMention(target)
                    onAction(ConversationListUiAction.ScrollToMessageId(target.messageId))
                }
            }

            is ConversationListUiAction.MentionSeen -> {
                _messagesUiState.value.nextMention?.takeIf { it.messageId == action.messageId }?.let(::advancePastMention)
            }

            is ConversationListUiAction.ScrollToMessageId -> {
                val conversationId = _uiState.value.selectedConversationId
                if (conversationId != null) {
                    viewModelScope.launch {
                        try {
                            jumpCoordinator.jumpToMessage(conversationId, action.messageId)
                        } catch (e: Exception) {
                            Logger.e(throwable = e, tag = TAG) {
                                "jump-to-message failed id=$conversationId message=${action.messageId}: ${e.message}"
                            }
                            sendEvent(ShowErrorMessage(MR.string.chat_error_scroll_to_message, e.message ?: ""))
                        }
                    }
                }
            }

            is ConversationListUiAction.OpenReplyTarget -> messageActionsHandler.handleOpenReplyTarget(action)
            is ConversationListUiAction.OpenMoment -> _uiState.value.selectedConversationId?.let { conversationId ->
                sendEvent(ConversationListUiEvent.NavigateToMoments(conversationId, action.momentMessageIds))
            }
            is ConversationListUiAction.MarkMoment -> momentMarkHandler.mark(action.message, action.payloadKeys)
            is ConversationListUiAction.RemoveMoment -> momentMarkHandler.unmark(action.message, action.payloadKeys)
            is ConversationListUiAction.HideMoment -> momentMarkHandler.hide(action.message, action.payloadKeys)

            ConversationListUiAction.DismissEventDetailFromReply -> messageActionsHandler.handleDismissEventDetailFromReply()

            is ConversationListUiAction.LoadOlderMessages -> {
                viewModelScope.launch { chatMessageStream.loadOlderMessages(action.conversationId) }
            }

            is ConversationListUiAction.LoadOlderMessagesFromServer -> {
                viewModelScope.launch {
                    try {
                        chatMessageStream.loadOlderMessagesFromServer(action.conversationId)
                    } catch (e: Exception) {
                        Logger.e(throwable = e, tag = TAG) {
                            "load older from server failed id=${action.conversationId}: ${e.message}"
                        }
                        sendEvent(ShowErrorMessage(MR.string.chat_error_load_older_messages, e.message ?: ""))
                    }
                }
            }

            is ConversationListUiAction.LoadNewerMessages -> {
                viewModelScope.launch { chatMessageStream.loadNewerMessages(action.conversationId) }
            }

            is ConversationListUiAction.ScrollToLatest -> {
                // Mark the reload as scroll-to-latest BEFORE loading: when the
                // user is paged deep into history (hasNewerMessages == true) the
                // loaded window's bottom isn't the real latest message, so we
                // reload the newest page. The next observeMessages emission for
                // this conversation then resolves a triggerScroll bottom anchor
                // (see resolveScrollToLatestPosition) instead of leaving the
                // listState parked at its stale history index.
                pendingScrollToLatest.add(action.conversationId)
                viewModelScope.launch { chatMessageStream.loadConversation(action.conversationId) }
            }

            is ConversationListUiAction.ConsumeScrollToLatestRequest -> {
                _messagesUiState.update { it.copy(scrollToLatestRequest = null) }
            }

            is ConversationListUiAction.ClearHighlightedMessage -> messageActionsHandler.handleClearHighlightedMessage()

            is ConversationListUiAction.SaveFile -> mediaDownloadHandler.handleSaveFile(action)

            is ConversationListUiAction.DeleteMessageForEveryone -> messageActionsHandler.handleDeleteMessageForEveryone(action)

            is ConversationListUiAction.DeleteMessageForMe -> messageActionsHandler.handleDeleteMessageForMe(action)

            is ConversationListUiAction.MarkAsRead -> messageActionsHandler.handleMarkAsRead(action)

            is ConversationListUiAction.TogglePinConversation -> conversationLifecycleHandler.handleTogglePinConversation(action)

            is ConversationListUiAction.ToggleReaction -> messageActionsHandler.handleToggleReaction(action)

            is ConversationListUiAction.SendFile -> messageActionsHandler.handleSendFile(action)
            is ConversationListUiAction.ShareMoment -> messageActionsHandler.handleShareMoment(action)

            is ConversationListUiAction.AttachPlatformFile -> attachmentHandler.handleAttachPlatformFile(action)

            is ConversationListUiAction.AttachGalleryItem -> attachmentHandler.handleAttachGalleryItem(action)

            is ConversationListUiAction.UnAttachFile -> attachmentHandler.handleUnAttachFile(action)

            is ConversationListUiAction.MediaClicked -> mediaDownloadHandler.handleMediaClicked(action)

            is ConversationListUiAction.ShowMoreClicked -> mediaDownloadHandler.handleShowMoreClicked(action)

            is ConversationListUiAction.CloseFullScreenOverlay -> mediaDownloadHandler.handleCloseFullScreenOverlay()

            is ConversationListUiAction.ViewOnceViewerClosed -> mediaDownloadHandler.handleViewOnceViewerClosed(action)
            is ConversationListUiAction.ViewOnceScreenshot -> mediaDownloadHandler.handleViewOnceScreenshot(action)
            is ConversationListUiAction.ViewOnceReact -> mediaDownloadHandler.handleViewOnceReact(action)
            is ConversationListUiAction.ViewOnceReply -> mediaDownloadHandler.handleViewOnceReply(action)

            is ConversationListUiAction.ReplyToMessage -> messageActionsHandler.handleReplyToMessage(action)

            is ConversationListUiAction.BattleDiceRoll -> messageActionsHandler.handleBattleDiceRoll(action)

            ConversationListUiAction.CancelBattleDiceRoll -> messageActionsHandler.handleCancelBattleDiceRoll()

            is ConversationListUiAction.ForwardMessage -> messageActionsHandler.handleForwardMessage(action)

            is ConversationListUiAction.ForwardMessageSelectRecipient -> messageActionsHandler.handleForwardMessageSelectRecipient(action)

            is ConversationListUiAction.ForwardMessageSend -> messageActionsHandler.handleForwardMessageSend(action)
            is ConversationListUiAction.OpenSendTo -> messageActionsHandler.handleOpenSendTo(action)
            is ConversationListUiAction.SendToSelectRecipient -> messageActionsHandler.handleSendToSelectRecipient(action)
            is ConversationListUiAction.CloseSendTo -> messageActionsHandler.handleCloseSendTo()
            is ConversationListUiAction.ConfirmSendTo -> messageActionsHandler.handleConfirmSendTo { selectConversation(it) }
            is ConversationListUiAction.ChooseChatForFile -> {
                val earlier = _uiState.getAndUpdate {
                    val recipients = recipientGroups(it.activeConversations, contactService.contacts.value)
                    it.copy(uiDialog = ConversationListUiDialog.SendFile(action.path, action.name, recipients))
                }.uiDialog
                (earlier as? ConversationListUiDialog.SendFile)?.let { discardSentFile(it.path) }
            }
            is ConversationListUiAction.SendFileTo -> sendFileTo(action.recipient)
            ConversationListUiAction.CancelSendFile -> {
                (_uiState.value.uiDialog as? ConversationListUiDialog.SendFile)?.let { discardSentFile(it.path) }
                dialogClosed()
            }

            is ConversationListUiAction.CancelReplyToMessage -> messageActionsHandler.handleCancelReplyToMessage()

            is ConversationListUiAction.ShowReactionDetails -> messageActionsHandler.handleShowReactionDetails(action)

            is ConversationListUiAction.HideReactionDetails -> messageActionsHandler.handleHideReactionDetails()

            // region Pinned messages bar (#887)
            is ConversationListUiAction.CyclePinnedBar -> {
                val pinned = _messagesUiState.value.pinnedMessages
                if (pinned.isNotEmpty()) {
                    val nextIndex = (_messagesUiState.value.currentPinIndex + 1) % pinned.size
                    _messagesUiState.update { it.copy(currentPinIndex = nextIndex) }
                    onAction(ConversationListUiAction.ScrollToMessageId(pinned[nextIndex].id))
                }
            }

            is ConversationListUiAction.ShowPinnedMessagesSheet ->
                _messagesUiState.update { it.copy(uiSheet = MessageListUiSheet.PinnedMessages) }

            is ConversationListUiAction.TogglePinMessage -> viewModelScope.launch {
                // delete-style: allowed for every kind, independent of ActionPolicy.
                val isPinned = chatMessageStream.getMessage(action.messageId)?.isPinned ?: false
                if (isPinned) chatMessageActionService.unpinMessage(action.messageId, dismiss = true)
                else chatMessageActionService.pinMessage(action.messageId, manual = true)
            }

            is ConversationListUiAction.UnpinMessage -> viewModelScope.launch {
                chatMessageActionService.unpinMessage(action.messageId, dismiss = true)
            }
            // endregion

            is ConversationListUiAction.ShowContactInfo -> conversationLifecycleHandler.handleShowContactInfo(action)

            is ConversationListUiAction.ShowMessageInfo -> conversationLifecycleHandler.handleShowMessageInfo(action)

            is ConversationListUiAction.DismissSheet -> conversationLifecycleHandler.handleDismissSheet()

            is ConversationListUiAction.ConnectIdentities -> conversationLifecycleHandler.handleConnectIdentities(action)

            is ConversationListUiAction.ConnectToIdentity -> conversationLifecycleHandler.handleConnectToIdentity(action)

            is ConversationListUiAction.OpenConnectionRequestInOwnerConsole -> conversationLifecycleHandler.handleOpenConnectionRequestInOwnerConsole(action)

            is ConversationListUiAction.OpenSendConnectionRequestDialog -> conversationLifecycleHandler.handleOpenSendConnectionRequestDialog(action)

            is ConversationListUiAction.ShowConversationSettings -> conversationLifecycleHandler.handleShowConversationSettings(action)

            is ConversationListUiAction.IntroduceEveryone -> conversationLifecycleHandler.handleIntroduceEveryone(action)

            is ConversationListUiAction.IntroduceSendAnyway -> conversationLifecycleHandler.handleIntroduceSendAnyway(action)

            is ConversationListUiAction.IntroduceSendReadyOnly -> conversationLifecycleHandler.handleIntroduceSendReadyOnly(action)

            is ConversationListUiAction.IntroduceRetryPreflight -> conversationLifecycleHandler.handleIntroduceRetryPreflight(action)

            is ConversationListUiAction.IntroduceCancel -> conversationLifecycleHandler.handleIntroduceCancel()

            is ConversationListUiAction.ArchiveConversation -> conversationLifecycleHandler.handleArchiveConversation(action)

            is ConversationListUiAction.UnarchiveConversation -> conversationLifecycleHandler.handleUnarchiveConversation(action)

            is ConversationListUiAction.ShowArchivedMessagesClicked -> conversationLifecycleHandler.handleShowArchivedMessagesClicked()

            is ConversationListUiAction.ArchiveBackClicked -> conversationLifecycleHandler.handleArchiveBackClicked()

            is ConversationListUiAction.ClearConversation -> conversationLifecycleHandler.handleClearConversation(action)

            is ConversationListUiAction.DeleteConversation -> conversationLifecycleHandler.handleDeleteConversation(action)

            is ConversationListUiAction.ConfirmDeleteConversation -> conversationLifecycleHandler.handleConfirmDeleteConversation(action)

            is ConversationListUiAction.ConfirmLeaveAndDeleteConversation -> conversationLifecycleHandler.handleConfirmLeaveAndDeleteConversation(action)

            is ConversationListUiAction.AcceptRejoin -> conversationLifecycleHandler.handleAcceptRejoin(action)

            is ConversationListUiAction.DeclineRejoin -> conversationLifecycleHandler.handleDeclineRejoin(action)

            /* Clipboard image paste */
            is ConversationListUiAction.AttachClipboardImage -> attachmentHandler.handleAttachClipboardImage(action)
            is ConversationListUiAction.SendPastedGifAsSticker -> attachmentHandler.handleSendPastedGifAsSticker()
            is ConversationListUiAction.SendPastedGifAsGif -> attachmentHandler.handleSendPastedGifAsGif()
            is ConversationListUiAction.DismissPastedGif -> attachmentHandler.handleDismissPastedGif()

            is ConversationListUiAction.RequestCropAttachment -> attachmentHandler.handleRequestCropAttachment(action)

            is ConversationListUiAction.ApplyCropResult -> attachmentHandler.handleApplyCropResult(action)

            is ConversationListUiAction.RequestDrawAttachment -> attachmentHandler.handleRequestDrawAttachment(action)

            is ConversationListUiAction.ApplyDrawResult -> attachmentHandler.handleApplyDrawResult(action)

            is ConversationListUiAction.RemoveBackgroundAttachment -> attachmentHandler.handleRemoveBackground(action)

            is ConversationListUiAction.ApplyTrimResult -> attachmentHandler.handleApplyTrimResult(action)

            is ConversationListUiAction.SetSendQuality -> {
                userPreferences.setSendQuality(SendQualityApp.Chat, action.quality)
            }
            is ConversationListUiAction.ToggleStickerAttachment -> attachmentHandler.handleToggleStickerAttachment(action)

            is ConversationListUiAction.ShowRecordingHelp -> attachmentHandler.handleShowRecordingHelp()

            is ConversationListUiAction.StartRecording -> attachmentHandler.handleStartRecording(action)

            is ConversationListUiAction.StopRecording -> attachmentHandler.handleStopRecording(action)

            is ConversationListUiAction.CancelRecording -> attachmentHandler.handleCancelRecording()

            is ConversationListUiAction.BlockUser -> conversationLifecycleHandler.handleBlockUser(action)

            is ConversationListUiAction.ReportContent -> conversationLifecycleHandler.handleReportContent(action)

            /* Stickers */
            // Entry point into the sticker feature (tray open / save / import): run the
            // extend-permissions gate. If the optional Stickers drive isn't granted yet,
            // ExtendPermissionViewModel flips to ShowDialog and the host renders the shared
            // ExtendPermissionDialog (ask-permission flow, mirroring Moments). If it is
            // already granted, permissionsGranted emits true and the init observer
            // hot-mounts the drive. Either way no silent mount of an ungranted drive.
            is ConversationListUiAction.EnsureStickerDriveMounted ->
                stickerPermissionViewModel.recheckPermissions()

            is ConversationListUiAction.SendSavedSticker -> stickerHandler.handleSendSavedSticker(action)

            // Saving/importing a sticker needs the Stickers drive granted+mounted so the
            // new sticker syncs back to the tray. The handler awaits that grant (via
            // [StickerHandler.awaitDriveGranted], which surfaces the extend-permissions
            // dialog when not yet granted) BEFORE enqueuing the upload, so we never write
            // to an ungranted drive that the sync engine would silently drop.
            is ConversationListUiAction.SaveStickerFromMessage ->
                stickerHandler.handleSaveStickerFromMessage(action)

            is ConversationListUiAction.CreateStickerFromImage ->
                stickerCreator.create(action.bytes, action.contentType, action.conversationId)
            is ConversationListUiAction.SelectStickerVariant -> stickerCreator.selectVariant(action.variant)
            is ConversationListUiAction.ConfirmStickerCreate -> stickerCreator.confirm()
            is ConversationListUiAction.DismissStickerCreate -> stickerCreator.dismiss()

            is ConversationListUiAction.RemoveSticker -> stickerHandler.handleRemoveSticker(action)

            // Sticker-tap bottom sheet (WhatsApp-style): open the sheet, dismiss it, or
            // remove the saved copy created from this message. "Add to my stickers" reuses
            // SaveStickerFromMessage; "Save to device" reuses DownloadMedia.
            is ConversationListUiAction.ShowStickerOptions ->
                stickerHandler.handleShowStickerOptions(action)
            is ConversationListUiAction.DismissStickerOptions ->
                stickerHandler.handleDismissStickerOptions()
            is ConversationListUiAction.RemoveStickerFromMessage ->
                stickerHandler.handleRemoveStickerFromMessage(action)

            is ConversationListUiAction.OpenFileShare ->
                sendEvent(ConversationListUiEvent.NavigateToFileShare(action.sharer, action.circleId))

            is ConversationListUiAction.SaveContactCard -> {
                sendEvent(
                    ConversationListUiEvent.NavigateToSaveContactCard(
                        action.descriptor,
                        action.alreadySaved,
                    )
                )
            }

            is ConversationListUiAction.MessageIdentity -> {
                messageIdentity(action.odinId)
            }
        }
    }

    private fun updateMessageSearchResults(query: String) {
        val messages = _messagesUiState.value.messages
        if (query.isBlank()) {
            _messagesUiState.update {
                it.copy(
                    searchQuery = "",
                    searchResultMessageIds = emptyList(),
                    currentSearchResultIndex = -1,
                )
            }
            return
        }
        val lowerQuery = query.lowercase()
        val matchingIds = messages
            .filterIsInstance<MessageListContentModel.Message>()
            .filter { it.message.content.lowercase().contains(lowerQuery) }
            .map { it.message.id }
        val startIndex = if (matchingIds.isNotEmpty()) matchingIds.size - 1 else -1
        _messagesUiState.update {
            it.copy(
                searchQuery = query,
                searchResultMessageIds = matchingIds,
                currentSearchResultIndex = startIndex,
            )
        }
    }

    /**
     * Search results share [ConversationListUiState.conversationsContent] with the conversation
     * list, and their #1 row has nothing to do with the list's — never snapshot one.
     */
    private fun snapshotListTop() {
        if (conversationSearchTextState.text.isNotEmpty()) return
        val items =
            _uiState.value.conversationsContent as? ConversationListContentState.Items ?: return
        val topId = resolveTopConversationId(items.list) ?: return
        if (topId == _uiState.value.listTopSnapshotId) return
        userPreferences.conversationListTopId = topId
        _uiState.update { it.copy(listTopSnapshotId = topId) }
    }

    private fun retryInitialSync() {
        _uiState.update {
            it.copy(initialSyncFailed = false, conversationsContent = ConversationListContentState.Loading)
        }
        conversationStream.retryInitialLoad()
        runCatching { driveSyncManager?.syncDrive(chatTargetDrive.alias) }.onFailure {
            if (it is CancellationException) throw it
            Logger.w(tag = TAG, throwable = it) { "initial sync retry: syncDrive kick failed" }
        }
    }

    private fun updateListContent() {
        viewModelScope.launch {
            try {
                val searchQuery = conversationSearchTextState.text.toString()
                val filterByUnread = uiState.value.filterByUnread
                val conversationsPool =
                    if (filterByUnread) uiState.value.activeConversations.filter {
                        it.conversation.unreadCount > 0 || it.conversation.id == uiState.value.selectedConversationId
                    }
                    else uiState.value.activeConversations

                if (searchQuery.isEmpty()) {
                    val items = mutableListOf<ConversationListContentModel>()
                    val pinnedItems = conversationsPool
                        .filter { it.conversation.isPinned }
                        .map { conv -> ConversationListContentModel.Conversation(conv) }
                        .toPersistentList()
                    if (pinnedItems.isNotEmpty()) {
                        items.add(ConversationListContentModel.Header(MR.string.chat_search_result_pinned))
                        items.addAll(pinnedItems)
                    }

                    val normalItems = conversationsPool
                        .filter {
                            !it.conversation.isPinned && (it.conversation.conversationState == ConversationState.Active
                                    || it.conversation.conversationState == ConversationState.Left
                                    || it.conversation.conversationState == ConversationState.RejoinPending
                                    || it.conversation.conversationState == ConversationState.Removed)
                        }
                        .map { conv -> ConversationListContentModel.Conversation(conv) }
                        .toPersistentList()
                    val archivedCount =
                        conversationsPool.count { it.conversation.conversationState == ConversationState.Archived }

                    if (normalItems.isNotEmpty()) {
                        if (pinnedItems.isNotEmpty()) {
                            items.add(ConversationListContentModel.Header(MR.string.chat_search_result_conversations))
                        }
                        items.addAll(normalItems)
                    }

                    _uiState.update {
                        it.copy(
                            conversationsContent = if (items.isEmpty()) ConversationListContentState.Empty
                            else ConversationListContentState.Items(items.toPersistentList()),
                            archivedCount = archivedCount
                        )
                    }
                } else {
                    val result = mutableListOf<ConversationListContentModel>()

                    val conversations = conversationsPool.filter { conversation ->
                        conversation.matchesConversationQuery(searchQuery)
                    }.toPersistentList()
                    if (conversations.isNotEmpty()) {
                        result.add(
                            ConversationListContentModel.Header(
                                MR.string.chat_search_result_conversations
                            )
                        )
                        result.addAll(
                            conversations.map { ConversationListContentModel.Conversation(it) })
                    }

                    // Only search for message if filter by unread conversations filter is not
                    // enabled
                    if (!filterByUnread) {
                        val messages = chatMessageStream.searchMessages(searchQuery).records
                        if (messages.isNotEmpty()) {
                            result.add(
                                ConversationListContentModel.Header(
                                    MR.string.chat_search_result_messages
                                )
                            )
                            result.addAll(messages.map { ConversationListContentModel.Message(it) })
                        }
                    }

                    _uiState.update {
                        it.copy(
                            conversationsContent = if (result.isEmpty()) ConversationListContentState.EmptySearch(
                                searchQuery
                            )
                            else ConversationListContentState.Items(
                                result.toPersistentList()
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                sendEvent(ShowErrorMessage(MR.string.chat_error_load_conversations, e.message ?: ""))
            }
        }
    }
    /**
     * #887: one-shot prune of time-expired auto-pins for [conversationId] on open.
     * Ended events (now past endUtcMs, or startUtcMs + 1h when open-ended) and stale
     * live-location shares (now ≥ liveShareUntilMs) leave the pinned bar. The unpin
     * SYNCS (endUtcMs is absolute UTC, so every device agrees) — the pin clears on the
     * user's other devices too and the server stops carrying a stale pin. It is NOT a
     * dismissal: the message stays auto-pin-eligible if it somehow becomes live again.
     * A manually-pinned message ([MessageUiModel.isManuallyPinned]) is skipped — a
     * deliberate pin is sticky, even past the event's end.
     */
    private fun unpinExpiredPins(conversationId: Uuid) {
        viewModelScope.launch {
            val now = Clock.System.now().toEpochMilliseconds()
            val pinned = chatMessageStream.getPinnedMessages(conversationId)
            for (msg in pinned) {
                if (msg.isManuallyPinned) continue
                val expired = when (val content = msg.messageContent) {
                    is MessageContent.Event -> content.descriptor?.let {
                        now > (it.endUtcMs ?: (it.startUtcMs + 3_600_000L))
                    } ?: false
                    is MessageContent.Location -> {
                        val until = content.descriptor?.liveShareUntilMs
                        until != null && now >= until
                    }
                    else -> false
                }
                if (expired) chatMessageActionService.unpinMessage(msg.id)
            }
        }
    }

    private fun loadMessagesForConversation(
        conversationId: Uuid,
        messageIdForScroll: Uuid?,
        scrollToBottom: Boolean = false,
        trigger: ConversationLoadTrigger = ConversationLoadTrigger.Unknown
    ) {
        val loadStart = TimeSource.Monotonic.markNow()

        val hasCachedMessages = chatMessageStream.hasCachedMessages(conversationId)
        Logger.i(tag = "ConversationListViewModel") {
            "loadMessagesForConversation id=$conversationId hasCached=$hasCachedMessages trigger=$trigger"
        }

        // Freeze the unread boundary on a genuine open (selection transition), so
        // the "New messages" separator stays pinned in place while viewing — even
        // after mark-as-read advances lastRead and zeroes unreadCount. Reloads of
        // the already-open conversation must NOT re-capture, or the boundary would
        // reset to the (now advanced) lastRead and the separator would vanish.
        // Runs before selectedConversationId is flipped below, so the comparison
        // still sees the previous selection.
        val isNewSelection = _uiState.value.selectedConversationId != conversationId
        if (isNewSelection) {
            // Only one conversation is viewed at a time; drop any stale boundaries.
            frozenUnreadBoundary.clear()
            mentionCursor.clear()
            mentionCountAtRefresh = null
            _messagesUiState.update { it.copy(nextMention = null) }
            val convo = _uiState.value.activeConversations
                .find { it.conversation.id == conversationId }
                ?.conversation
            if (convo != null && convo.unreadCount > 0) {
                frozenUnreadBoundary[conversationId] = convo.lastRead
                if (convo.isGroup && convo.unreadMentionCount > 0) {
                    mentionCursor[conversationId] = convo.lastRead.toEpochMilliseconds()
                    refreshNextMention(conversationId)
                }
            }
            unpinExpiredPins(conversationId)
        }

        // Always mark loading here, even when hasCachedMessages == true.
        //
        // Previously this short-circuited to `isLoadingMessages = !hasCachedMessages`
        // so cached conversations skipped the loading state for instant-feel
        // switching — but that caused a race when rapidly switching between
        // a few cached conversations:
        //   1. This update fires (isLoadingMessages = false, scrollPosition = null).
        //   2. Pane's `remember(conversationId, isLoadingMessages)` re-evaluates
        //      with the new (id, false) keys, sees scrollPosition = null, and
        //      pre-inits LazyListState at Int.MAX_VALUE → land at bottom.
        //   3. The collect block below THEN runs, calls getScrollPosition, and
        //      writes the resolved scrollPosition to state — but the Pane's
        //      `remember` block doesn't re-fire because its keys are unchanged,
        //      so the LazyListState stays at the bottom.
        //   4. snapshotFlow then persists "bottom" as the new anchor, sticking
        //      the bug for that conversation.
        //
        // Holding loading=true until the collect block atomically lands
        // (messages, scrollPosition, isLoadingMessages=false) closes the race:
        // the Pane's remember only re-evaluates ONCE, with the resolved scroll.
        // The brief blank-screen window is the same one uncached switches
        // already have (a few ms of groupBy + clustering on Dispatchers.Default).
        _messagesUiState.update { state ->
            val base = if (isNewSelection) state.closeMediaViewer() else state
            base.copy(
                scrollPosition = null,
                isLoadingMessages = true,
                replyToMessage = null,
                replyToPayloadKey = null,
                // Drop the previous conversation's pinned bar on a real switch so it
                // doesn't flash stale pins before the new conversation's collector emits.
                pinnedMessages = if (isNewSelection) persistentListOf() else base.pinnedMessages,
                currentPinIndex = if (isNewSelection) 0 else base.currentPinIndex,
                awaitingJumpMessageId = null,
            )
        }

        // Flipped before the messages arrive, so navigation isn't held hostage to a cold-start
        // DB read.
        Logger.i(tag = "ConversationListViewModel") {
            "selectedConversationId set id=$conversationId (pending messages) trigger=$trigger"
        }
        _uiState.update { it.copy(selectedConversationId = conversationId) }

        // When loading message for newly selected conversation, cancel any previous job to
        // avoid observing multiple messageStreams
        currentConversationJob?.cancel()
        currentConversationJob = viewModelScope.launch {
            // Spinner watchdog: if the detail pane is still loading THIS conversation
            // after a generous threshold, log it (with elapsed) so a stuck/hung load is
            // visible in homebase.log even when it neither completed nor threw — the
            // signature of a real "infinity spinner" report. Diagnostic only; a
            // genuinely slow DB read is still allowed to finish.
            val watchdog = launch {
                delay(SPINNER_WATCHDOG_MS)
                if (_uiState.value.selectedConversationId == conversationId &&
                    _messagesUiState.value.isLoadingMessages
                ) {
                    Logger.w(tag = "ConversationListViewModel") {
                        "chat-details still loading after ${SPINNER_WATCHDOG_MS}ms id=$conversationId " +
                            "trigger=$trigger sinceSelected=${loadStart.elapsedNow()} — " +
                            "load has not completed or failed"
                    }
                }
            }
            launch {
                chatMessageStream.observePinnedMessages(conversationId).collect { pinned ->
                    val exitedAt = exitedAtFor(conversationId)
                    val list = pinned.filterNot { it.isHiddenByExit(exitedAt) }.toPersistentList()
                    _messagesUiState.update { state ->
                        state.copy(
                            pinnedMessages = list,
                            currentPinIndex = if (list.isEmpty()) 0
                            else state.currentPinIndex.coerceIn(0, list.size - 1),
                        )
                    }
                }
            }

            try {
                jumpCoordinator.arm(conversationId, messageIdForScroll)
                var setInitialScroll = true

                if (!hasCachedMessages) {
                    val savedAnchor = if (!scrollToBottom) {
                        userPreferences.getConversationScrollAnchor(conversationId.toString())
                    } else null
                    val anchorTarget = messageIdForScroll ?: savedAnchor
                    Logger.d(tag = "ChatPaging") {
                        "open conversationId=$conversationId hasCached=false scrollToBottom=$scrollToBottom " +
                            "savedAnchor=$savedAnchor messageIdForScroll=$messageIdForScroll → " +
                            (if (anchorTarget != null) "loadAround($anchorTarget)" else "loadLatest")
                    }
                    if (anchorTarget != null) {
                        // Around-anchor open: load a centered window so the
                        // user lands exactly where they left off, even if many
                        // newer messages arrived since. The fallback inside
                        // loadConversationAroundMessage covers the case where
                        // the anchor's message has been purged from the DB.
                        val found = chatMessageStream
                            .loadConversationAroundMessage(conversationId, anchorTarget)
                        logJumpTargetLookup(conversationId, anchorTarget, found, trigger)
                        if (!found && messageIdForScroll != null) {
                            handleJumpTargetMiss(conversationId, messageIdForScroll, trigger) {
                                jumpCoordinator.disarm()
                            }
                        }
                    } else {
                        chatMessageStream.loadConversation(conversationId)
                    }
                } else if (messageIdForScroll != null) {
                    // Cached, but the jump target may live outside the in-memory
                    // window (e.g. an album item older than the ~PAGE_SIZE window);
                    // reusing that window would never contain it.
                    Logger.d(tag = "ChatPaging") {
                        "open conversationId=$conversationId hasCached=true target=$messageIdForScroll " +
                            "→ ensureWindowContains"
                    }
                    val found = jumpCoordinator.ensureWindowContains(conversationId, messageIdForScroll)
                    logJumpTargetLookup(conversationId, messageIdForScroll, found, trigger)
                    if (!found) {
                        handleJumpTargetMiss(conversationId, messageIdForScroll, trigger) {
                            jumpCoordinator.disarm()
                        }
                    }
                } else {
                    Logger.d(tag = "ChatPaging") {
                        "open conversationId=$conversationId hasCached=true → reuse window"
                    }
                }

                chatMessageStream.observeMessages(conversationId).collect { messageState ->
                    when (messageState) {
                        is ChatMessagesData.Initializing -> {
                            // ignore
                        }

                        is ChatMessagesData.Messages -> {
                            val exitedAt = exitedAtFor(conversationId)

                            val window = messageState.window
                            val windowMessages = window.messages
                            var agentUiReplies: List<MessageUiModel> = emptyList()
                            val messagesModels = withContext(Dispatchers.Default) {
                                // Soft-delete display lives at the SQL layer now (see
                                // ChatMessageStream.fetchMessages): note-to-self filters
                                // tombstones out, regular conversations keep them. We let
                                // the in-memory window mirror SQL on the next page load —
                                // a just-deleted note-to-self message remains visible as a
                                // "Deleted File" tombstone briefly and disappears on the
                                // next visit. Single source of truth.
                                // Replies to a loaded agent card show on the card, so they neither take a row nor split the agent's cluster.
                                val (messages, folded) = foldAgentUiReplies(windowMessages.filterNot { it.isHiddenByExit(exitedAt) })
                                agentUiReplies = folded
                                // Top of the list: spinner while older messages page in,
                                // Header (avatar + group title) only once we've reached the
                                // start of the conversation. Otherwise the Header would sit
                                // ambiguously between loaded pages and read as "you've
                                // reached the beginning" when you haven't.
                                val models: MutableList<MessageListContentModel> = mutableListOf()
                                if (window.hasOlderMessages) {
                                    models.add(MessageListContentModel.LoadingOlder)
                                } else if (window.serverHasMoreOlder) {
                                    // Local EOS on a windowed-synced drive: older history may
                                    // still exist on the server (#1223).
                                    models.add(MessageListContentModel.LoadServerHistory)
                                } else {
                                    models.add(MessageListContentModel.Header)
                                }

                                models.addAll(
                                    messageListRows(
                                        messages = messages,
                                        momentsInChat = developerPreferences.momentsInChatEnabled.value,
                                        self = credentialsManager.getActiveDomain(),
                                        timezone = TimeZone.currentSystemDefault(),
                                    )
                                )
                                if (window.hasNewerMessages) {
                                    models.add(MessageListContentModel.LoadingNewer)
                                }
                                models
                            }

                            // Insert "New Messages" separator before the first unread message.
                            // Position it from the boundary frozen at open time (see
                            // loadMessagesForConversation top), NOT the live lastRead/unreadCount —
                            // so it stays pinned while viewing instead of vanishing once
                            // mark-as-read advances lastRead and zeroes unreadCount.
                            val frozenBoundary = frozenUnreadBoundary[conversationId]
                            val currentOdinId = _uiState.value.ownerSession?.odinId
                            if (frozenBoundary != null) {
                                val firstUnreadIdx = messagesModels.indexOfFirst {
                                    it is MessageListContentModel.Message &&
                                        it.message.sender != currentOdinId &&
                                        it.message.userDate > frozenBoundary
                                }
                                if (firstUnreadIdx > 0) {
                                    messagesModels.add(firstUnreadIdx, MessageListContentModel.UnreadSeparator)
                                }
                            }

                            // Scroll handling: navigate to a specific message (search results,
                            // cross-conversation jumps, etc.). The user's own just-sent messages
                            // are handled by the LazyColumn auto-follow effect in ConversationContent.kt,
                            // which only scrolls when the user was already at the bottom. Forcing
                            // a scroll-to-new-message here would yank the user out of history.
                            messageActionsHandler.pendingMessageId = null
                            // Read BEFORE resolvePendingJump disarms, so the anchor
                            // persist below still sees the id it landed on.
                            val targetMessageId = jumpCoordinator.pendingTarget
                            val indexOfMessageForScroll =
                                (jumpCoordinator.resolvePendingJump(messagesModels)
                                    as? JumpTargetResolution.Landed)?.index

                            val newScroll = when {
                                // ScrollToLatest reload: the user tapped the
                                // scroll-to-bottom FAB while paged into history.
                                // .remove() consumes the flag once and reports
                                // whether it was set. Land on the newest message.
                                pendingScrollToLatest.remove(conversationId) -> {
                                    Logger.i("Scroll-to-latest: landing at newest message")
                                    resolveScrollToLatestPosition(messagesModels)
                                }

                                indexOfMessageForScroll != null -> {
                                    Logger.i("Setting scroll position: $indexOfMessageForScroll")
                                    ScrollPosition(
                                        firstVisibleItemIndex = indexOfMessageForScroll,
                                        triggerScroll = true,
                                        animate = true,
                                    )
                                }

                                // New-messages landing: on the initial open of a
                                // conversation that has unread messages, land with the
                                // "New messages" separator at the top of the viewport so
                                // the new messages are visible instead of hidden below the
                                // fold. Pre-init (triggerScroll = false), same as the
                                // saved-anchor path below — no scroll flash, and a real
                                // bounded index (not the Int.MAX_VALUE sentinel). Takes
                                // priority over the saved anchor: surfacing new messages is
                                // the point. An explicit jump to a specific message
                                // (indexOfMessageForScroll, above) still wins.
                                setInitialScroll && !scrollToBottom &&
                                    messagesModels.any { it is MessageListContentModel.UnreadSeparator } -> {
                                    val separatorIndex = messagesModels.indexOfFirst {
                                        it is MessageListContentModel.UnreadSeparator
                                    }
                                    Logger.i("Landing on new-messages separator at index $separatorIndex")
                                    ScrollPosition(firstVisibleItemIndex = separatorIndex)
                                }

                                setInitialScroll && !scrollToBottom -> {
                                    Logger.i("Getting saved scroll position")
                                    getScrollPosition(conversationId, messagesModels)
                                }

                                else -> {
                                    Logger.i("No saved scroll position")
                                    null
                                }
                            }

                            // Persist the anchor only when we just landed on a freshly
                            // requested message (the messageIdForScroll path). The
                            // saved-anchor path doesn't need to re-persist itself, and
                            // the user-scroll path persists via SaveScrollPosition.
                            if (indexOfMessageForScroll != null && targetMessageId != null) {
                                userPreferences.setConversationScrollAnchor(
                                    conversationId.toString(),
                                    targetMessageId,
                                )
                                userPreferences.setConversationScrollOffset(
                                    conversationId.toString(),
                                    newScroll!!.firstVisibleItemScrollOffset,
                                )
                            }

                            if (setInitialScroll) {
                                // Crisp proof that the detail pane is no longer
                                // gated on messages: this is the gap between the
                                // synchronous selectedConversationId flip and the
                                // first messages payload landing in the UI. If
                                // it's long, navigation already completed (tap →
                                // detailPane render) without waiting for it.
                                Logger.i(tag = "ConversationListViewModel") {
                                    "messages first emission id=$conversationId messageCount=${messagesModels.size} sinceSelected=${loadStart.elapsedNow()}"
                                }
                            }

                            _messagesUiState.update {
                                it.copy(
                                    isLoadingMessages = false,
                                    messages = messagesModels.toPersistentList(),
                                    agentUiReplies = agentUiReplies.toPersistentList(),
                                    scrollPosition = newScroll
                                        ?: it.scrollPosition?.takeIf { pos -> pos.triggerScroll },
                                    hasOlderMessages = window.hasOlderMessages,
                                    hasNewerMessages = window.hasNewerMessages,
                                    isLoadingOlder = window.isLoadingOlder,
                                    isLoadingNewer = window.isLoadingNewer,
                                    serverHasMoreOlder = window.serverHasMoreOlder,
                                    isLoadingOlderFromServer = window.isLoadingOlderFromServer,
                                )
                            }

                            if (setInitialScroll) {
                                val totalElapsed = loadStart.elapsedNow()
                                Logger.d(tag = "ConversationLoad") {
                                    "conversationId=$conversationId " +
                                            "messageCount=${messagesModels.size} " +
                                            "cached=$hasCachedMessages " +
                                            "total=$totalElapsed"
                                }
                            }

                            setInitialScroll = false
                        }
                    }
                }
            } catch (_: CancellationException) {
                // ignore — a new selection cancels this job; the new job owns the
                // loading state for the conversation being switched to.
            } catch (e: Exception) {
                // Previously snackbar-only (invisible in homebase.log) AND the spinner
                // was never cleared — a failed load (DB error, deserialization, …) left
                // the detail pane spinning forever (the reported "infinity spinner").
                Logger.e(throwable = e, tag = "ConversationListViewModel") {
                    "loadMessagesForConversation failed id=$conversationId trigger=$trigger: ${e.message}"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_load_messages, e.message ?: ""))
            } finally {
                watchdog.cancel()
                // Backstop so the detail pane can never spin forever: the success path
                // clears isLoadingMessages inside the collect; this covers an error or an
                // unexpected end (cancellation/scope teardown) while still on this
                // conversation. Guarded (see [shouldClearLoadingSpinnerOnLoadEnd]) so a
                // cancellation from switching conversations — which already set
                // isLoadingMessages=true for the NEW conversation — can't wipe its
                // spinner. Reaching here with loading still true is abnormal (the success
                // path should have cleared it), so log it loudly.
                if (shouldClearLoadingSpinnerOnLoadEnd(
                        selectedConversationId = _uiState.value.selectedConversationId,
                        conversationId = conversationId,
                        stillLoading = _messagesUiState.value.isLoadingMessages,
                    )
                ) {
                    Logger.w(tag = TAG) {
                        "chat-details spinner backstop fired id=$conversationId trigger=$trigger " +
                            "sinceSelected=${loadStart.elapsedNow()} — clearing a spinner the load left set"
                    }
                    _messagesUiState.update { it.copy(isLoadingMessages = false) }
                }
            }
        }
    }

    /**
     * Resolve the persisted scroll anchor for [conversationId] against the
     * freshly-loaded [messages] list. The anchor is a message uniqueId — we
     * scan the list for the matching [MessageListContentModel.Message] and
     * return its index. Returns `null` when no anchor was saved, when the
     * anchor isn't in the current window (deleted, not-yet-synced, or one of
     * the rare race cases), or when the offset wasn't saved alongside it.
     * The caller falls through to the "land at bottom" path in those cases.
     */
    private fun getScrollPosition(
        conversationId: Uuid,
        messages: List<MessageListContentModel>,
    ): ScrollPosition? {
        val anchor =
            userPreferences.getConversationScrollAnchor(conversationId.toString()) ?: return null
        val firstVisibleItemScrollOffset =
            userPreferences.getConversationScrollOffset(conversationId.toString()) ?: return null
        val resolvedIndex = resolveAnchorIndex(messages, anchor) ?: return null
        return ScrollPosition(
            firstVisibleItemIndex = resolvedIndex,
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
        )
    }

    private fun sendEvent(event: ConversationListUiEvent) {
        events.send(event)
    }

    /**
     * A jump-to-message (album item, search result, cross-conversation link)
     * resolved to a message that's no longer on disk, so no window could be
     * centered on it. Surface a snackbar instead of silently landing on the
     * latest page, and log it so the miss is visible in homebase.log.
     *
     * The copy claims a deletion, so this is not used for a notification tap — see
     * [shouldWaitForJumpTarget].
     */
    private fun reportJumpTargetUnavailable(conversationId: Uuid, messageId: Uuid) {
        Logger.w(tag = TAG) {
            "jump-to-message target unavailable id=$conversationId message=$messageId — " +
                "anchor not in DB, landed on latest page"
        }
        sendEvent(ShowInfoMessage(MR.string.conversation_jump_message_unavailable))
    }

    /** In the window but never rendered (past the exit cutoff, or a moment left out), so no window satisfies the jump. */
    private fun reportJumpTargetExcluded(conversationId: Uuid, messageId: Uuid) {
        Logger.w(tag = TAG) {
            "jump-to-message target excluded id=$conversationId message=$messageId — " +
                "past exitedAt or a moment left out of the list"
        }
        val afterExit = chatMessageStream.messageInWindow(conversationId, messageId)
            ?.isHiddenByExit(exitedAtFor(conversationId)) == true
        sendEvent(
            ShowInfoMessage(
                if (afterExit) MR.string.conversation_jump_message_after_exit
                else MR.string.conversation_jump_message_unavailable,
            ),
        )
    }

    private fun exitedAtFor(conversationId: Uuid): Instant? =
        _uiState.value.activeConversations
            .find { it.conversation.id == conversationId }
            ?.conversation?.exitedAt

    private fun isExcludedFromView(conversationId: Uuid, messageId: Uuid): Boolean {
        val window = chatMessageStream.messagesInWindow(conversationId)
        val message = window.firstOrNull { it.id == messageId } ?: return false
        return message.isHiddenByExit(exitedAtFor(conversationId)) ||
            (developerPreferences.momentsInChatEnabled.value &&
                messageId in momentsInWindow(window, _uiState.value.ownerSession?.odinId).leftOut)
    }

    private fun logJumpTargetLookup(
        conversationId: Uuid,
        messageId: Uuid,
        found: Boolean,
        trigger: ConversationLoadTrigger,
    ) {
        if (trigger != ConversationLoadTrigger.NotificationResolved) return
        Logger.i(tag = "NotifTap") {
            "message stage: convo=$conversationId msg=$messageId anchorFound=$found " +
                (if (found) "(window centered on it)" else "(no DriveMainIndex row — entering bounded wait)")
        }
    }
}

/**
 * Leading-edge debounce policy for the conversation-list combine. The list's sources
 * (ownerSession, connectionStatusFlow) re-emit continuously through the auth/connect
 * lifecycle; a flat debounce would withhold the already-ready cached list until that storm
 * settled (~when the connection goes online — the "blocked until green" bug).
 *
 * The first ready snapshot is granted the leading edge (0ms) so the cached list renders
 * immediately; everything after is coalesced at 50ms so the storm is a few re-sorts, not
 * one per source emission.
 *
 * Stateful (remembers whether the first ready snapshot has been granted) — use one instance
 * per collect, on a single coroutine. Owning the flag here keeps it out of the ViewModel
 * and lets ConversationListDebounceTest exercise the real policy instead of a mirror.
 */
internal class ConversationListDebounce {
    private var firstReadyEmitted = false

    /** Debounce timeout (ms) for a combine emission with the given [dataReady]. */
    fun timeoutMillisFor(dataReady: Boolean): Long {
        val timeout = if (dataReady && !firstReadyEmitted) 0L else 50L
        if (timeout == 0L) firstReadyEmitted = true
        return timeout
    }
}

/**
 * Whether the message-load backstop should clear the chat-details loading spinner when a
 * load coroutine ends. The success path clears it inside the observeMessages collect; this
 * guards the `finally` backstop that catches an error / unexpected cancellation / hung load
 * that left the spinner set (the reported "infinity spinner").
 *
 * Clears only when (a) THIS conversation is still the selected one — so a cancellation from
 * switching conversations, which already armed the spinner for the NEW conversation, can't
 * wipe it — and (b) the spinner is actually still up (reaching the backstop with it already
 * cleared is the normal success case, nothing to do).
 *
 * Pure so SpinnerBackstopGuardTest can pin the rule without a ViewModel.
 */
internal fun shouldClearLoadingSpinnerOnLoadEnd(
    selectedConversationId: Uuid?,
    conversationId: Uuid,
    stillLoading: Boolean,
): Boolean = stillLoading && selectedConversationId == conversationId

/**
 * Decides whether a pending notification tap is ready to be resolved
 * against the current conversation list snapshot. Returns the tap
 * when the snapshot already contains the tap's conversation id —
 * caller then routes to the conversation + message.
 *
 * No `dataReady` gate: a fast-path collector in the VM force-loads
 * the tap's conversation directly from the local DB the moment a tap
 * is set, so by the time the conversation appears in `items` we know
 * it's locally available and safe to navigate to — even if
 * `ConversationStream.start()` hasn't finished its full enrichment
 * pipeline. The deferred fallback (sync delivers the conversation
 * later) keeps working because `processConversationBatchIncrementally`
 * also mutates `items`, which re-emits the StateFlow.
 *
 * Pure function so unit tests can exercise the resolution policy
 * without spinning up a VM.
 */
internal fun resolveNotificationTap(
    tap: PendingNotificationTap.Tap?,
    conversationIds: Set<Uuid>,
): PendingNotificationTap.Tap? {
    if (tap == null) return null
    return tap.takeIf { conversationIds.contains(it.conversationId) }
}

internal fun shouldRefreshLiveMention(
    pending: NextMention?,
    isGroup: Boolean,
    unreadMentionCount: Int,
    countAtLastRefresh: Int?,
): Boolean = isGroup && unreadMentionCount > 0 && (pending == null || unreadMentionCount != countAtLastRefresh)

internal fun mentionCursorSeed(frozenUnreadBoundary: Instant?, lastRead: Instant): Long =
    (frozenUnreadBoundary ?: lastRead).toEpochMilliseconds()
