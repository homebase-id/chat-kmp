package id.homebase.chat.messageinfo

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.OutboxSync
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatDeliveryStatus
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ResendOutcome
import id.homebase.chat.services.toChatDeliveryStatus
import id.homebase.chat.services.toErrorDetailRes
import id.homebase.core.contacts.ContactService
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.ui.navigation.Route
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import id.homebase.core.util.waitingToSendReason
import id.homebase.resources.MR
import id.homebase.resources.error_delivery_failed
import id.homebase.resources.msg_retry_failed
import id.homebase.resources.msg_retry_media_unavailable
import id.homebase.resources.msg_send_again_failed
import id.homebase.resources.msg_send_again_not_queued
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

class MessageInfoViewModel(
    savedStateHandle: SavedStateHandle,
    private val chatMessageStream: ChatMessageStream,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val driveFileProvider: DriveFileProvider,
    private val contactService: ContactService,
    private val chatMessageActionService: ChatMessageActionService,
    private val chatMessageSenderService: ChatMessageSenderService,
    private val outboxSync: OutboxSync,
) : ViewModel() {

    val messageInfo = savedStateHandle.toRoute<Route.MessageInfo>()
    private val _uiState = MutableStateFlow(MessageInfoUiState())
    val uiState: StateFlow<MessageInfoUiState> = _uiState.asStateFlow()

    private val _events = Channel<MessageInfoUiEvent>(Channel.BUFFERED)
    val events: Flow<MessageInfoUiEvent> = _events.receiveAsFlow()

    // Guards the one-shot server existence check so a session arriving after the
    // message (or vice-versa) can't kick it twice.
    private var serverCheckStarted = false

    private var delivery: MessageDelivery? = null
    private val refreshing = Mutex()

    init {
        viewModelScope.launch {
            ownerSessionRepository.user.collect { session ->
                _uiState.update { it.copy(ownerSession = session) }
                recomputeSendStatus()
                startServerCheckIfNeeded()
            }
        }
        viewModelScope.launch {
            try {
                val message = chatMessageStream.getMessage(Uuid.parse(messageInfo.messageId))
                _uiState.update {
                    it.copy(
                        message = message,
                        isLoading = false,
                        isTransferHistoryLoading = true,
                        isReactionsLoading = true,
                    )
                }
                recomputeSendStatus()
                startServerCheckIfNeeded()

                message?.let {
                    follow(it.id)
                    startDelivery(it)
                    followReactions(it)
                }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTransferHistoryLoading = false,
                        isReactionsLoading = false,
                    )
                }
            }
        }
    }

    private fun follow(messageId: Uuid) {
        viewModelScope.launch {
            merge(
                chatMessageStream.messageChanges(messageId),
                outboxSync.rowChanges(chatTargetDrive.alias),
                // Its value now makes the first read, so it comes after the others listen.
                outboxSync.online,
            ).conflate().collect { refresh(messageId) }
        }
    }

    /** The message and its outbox row as they are now. */
    private suspend fun refresh(messageId: Uuid) = refreshing.withLock {
        try {
            // Before the row: a send takes its row away first, so the other way round it could look sent with a row left over.
            val message = chatMessageStream.getMessage(messageId)
            val row = outboxSync.pendingRowSnapshot(chatTargetDrive.alias, messageId)
            val blocker = row?.takeIf { it.dependencyPending }?.let { outboxSync.blockingRowSnapshot(chatTargetDrive.alias, messageId) }
            _uiState.update { it.copy(message = message ?: it.message, outboxRow = row, blockingRow = blocker) }
            recomputeSendStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "MessageInfo: message or outbox row not re-read uniqueId=$messageId" }
        }
    }

    /** A message opened while it waited gets the server's file id once it's sent, before the chat's own window has it. */
    private suspend fun currentFileId(message: MessageUiModel) = chatMessageStream.getMessageFile(message.id)?.fileId ?: message.fileId

    private fun followReactions(message: MessageUiModel) {
        viewModelScope.launch {
            chatMessageStream.messageChanges(message.id).onStart { emit(Unit) }.conflate().collect {
                try {
                    val reactions = chatMessageActionService.getReactions(message.id, currentFileId(message)).map { reaction ->
                        ReactionUiModel(
                            odinId = reaction.odinId.domainName,
                            displayName = contactService.resolveByOdinId(reaction.odinId).name,
                            emoji = reaction.emoji,
                        )
                    }
                    _uiState.update { it.copy(reactions = reactions) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(e) { "MessageInfo: reactions not read uniqueId=${message.id}" }
                }
                _uiState.update { it.copy(isReactionsLoading = false) }
            }
        }
    }

    private fun startDelivery(message: MessageUiModel) {
        val delivery = MessageDelivery(
            readHistory = {
                driveFileProvider.getTransferHistory(chatTargetDrive.alias, currentFileId(message))?.history?.results.orEmpty()
            },
            sendsToRetry = { chatMessageSenderService.sendsToRetry(message.conversationId, it) },
            send = { failed, queued -> chatMessageSenderService.sendAgain(_uiState.value.message ?: message, failed, queued) },
            onFailure = ::reportSendAgainFailure,
        )
        this.delivery = delivery
        viewModelScope.launch {
            delivery.state.collect(::showDelivery)
        }
        viewModelScope.launch { delivery.load() }
        viewModelScope.launch { chatMessageStream.messageChanges(message.id).conflate().collect { delivery.load(keepShown = true) } }
    }

    private fun showDelivery(state: MessageDelivery.State) {
        _uiState.update {
            it.copy(
                recipients = state.history.map { entry ->
                    RecipientStatusUiModel(
                        odinId = entry.recipient,
                        displayName = contactService.resolveByOdinId(OdinId(entry.recipient)).name,
                        deliveryStatus = entry.toChatDeliveryStatus(),
                        errorDetailRes = entry.toErrorDetailRes(),
                    )
                },
                canSendAgain = state.toRetry.isNotEmpty(),
                isTransferHistoryLoading = state.isLoading,
                transferHistoryFailed = state.loadFailed,
            )
        }
        recomputeSendStatus()
    }

    private suspend fun sendAgain(delivery: MessageDelivery) {
        delivery.sendAgain()
        showDelivery(delivery.state.value)
    }

    private fun reportSendAgainFailure(failure: SendAgainFailure) {
        Logger.w { "MessageInfo: send again uniqueId=${messageInfo.messageId} $failure" }
        val event = when (failure) {
            is SendAgainFailure.NotSent -> MessageInfoUiEvent.RetryFailed(
                MR.string.msg_send_again_failed,
                listOf(names(failure.recipients), failure.error.failureReason()),
            )

            is SendAgainFailure.NotQueued ->
                MessageInfoUiEvent.RetryFailed(MR.string.msg_send_again_not_queued, listOf(names(failure.recipients)))

            is SendAgainFailure.Refused -> {
                val status = failure.entries.map { it.latestTransferStatus }.distinct().singleOrNull()
                val reason = status?.toErrorDetailRes() ?: MR.string.error_delivery_failed
                MessageInfoUiEvent.RetryFailed(
                    MR.string.msg_send_again_failed,
                    listOf(names(failure.entries.map { OdinId(it.recipient) }), FailureReason.Known(reason)),
                )
            }
        }
        _events.trySend(event)
    }

    private fun names(recipients: List<OdinId>) =
        FailureReason.Quoted(recipients.joinToString(", ") { contactService.resolveByOdinId(it).name })

    /**
     * Recompute the outgoing send-status fields from the current message, owner
     * session, and server-presence. Cheap and idempotent — safe to call whenever
     * any of those inputs change (message load, session arrival, server check).
     */
    private fun recomputeSendStatus() {
        _uiState.update { state ->
            val message = state.message ?: return@update state
            val isOwn = message.isFromActiveUser(state.ownerSession?.odinId)
            val result = deriveSendStatus(
                isOwnMessage = isOwn,
                isPendingSend = message.isPendingSend,
                isFailedSend = message.isFailedSend,
                // The history is read from the server; the message may not have its latest totals yet.
                deliveryFailed = if (state.recipients.isEmpty()) {
                    message.messageAppData.deliveryStatus == ChatDeliveryStatus.Failed.value
                } else {
                    state.recipients.any { it.deliveryStatus == ChatDeliveryStatus.Failed }
                },
                serverPresence = state.serverPresence,
                canSendAgain = state.canSendAgain,
                isRetrying = state.isRetrying,
                // Our own copy has no server version until the create lands.
                isEditQueued = state.outboxRow != null && message.versionTag != Uuid.NIL,
            )
            // The outbox row (when present) overrides the tag/server view —
            // a queued item is "still sending", whatever the tags claim — but a
            // delivered message can still carry a dead/lingering row (handled in
            // retryUiState, which keeps the settled status + offers Try-now).
            val row = state.outboxRow.takeIf { isOwn }
            val overlay = retryUiState(
                base = result,
                inOutbox = row != null,
                isActivelyUploading = row?.isActivelyUploading == true,
            )
            // When blocked on an earlier message, the meaningful progress (attempt
            // #, countdown, reason, checked-out/stuck) is the BLOCKER's, not this
            // gated row's — that's the message that has to send first.
            val waiting = row?.dependencyPending == true
            val effective = if (waiting) state.blockingRow else row
            state.copy(
                isOwnMessage = isOwn,
                sendState = overlay.sendState,
                retryMode = overlay.retryMode,
                canTryNow = overlay.canTryNow && !state.isTryingNow,
                attemptNumber = effective?.let { (it.checkOutCount + 1).toInt() },
                nextAttemptAtMs = if (state.isTryingNow) state.nextAttemptAtMs
                else effective?.let { nextAttemptDeadlineMs(it.isCheckedOut, it.nextRunTime) },
                waitingOnEarlierMessage = waiting,
                waitingReason = effective?.lastError?.waitingToSendReason(),
                failureDetails = effective?.errorReport,
                isCheckedOut = effective?.isCheckedOut == true,
                isActivelyUploading = effective?.isActivelyUploading == true,
                // Offline only matters while something is actually queued.
                outboxIsOffline = row != null && !outboxSync.isCurrentlyOnline(),
                // The server's copy can arrive while its upload is still finishing.
                hasLingeringOutboxRow = row != null && !row.isActivelyUploading &&
                    (overlay.sendState == OutgoingSendState.Sent ||
                        overlay.sendState == OutgoingSendState.DeliveryFailed),
            )
        }
    }

    /**
     * For an own message that is still pending or has failed to send, confirm
     * by uniqueId whether the file actually exists on the server. This resolves
     * the "opened info before the send settled" race (pending + Present ⇒ Sent)
     * and decides whether a future retry is a Create or an Update. A network
     * failure leaves presence Unknown — never throws into the UI.
     */
    private fun startServerCheckIfNeeded() {
        if (serverCheckStarted) return
        val state = _uiState.value
        val message = state.message ?: return
        val isOwn = message.isFromActiveUser(state.ownerSession?.odinId)
        if (!isOwn) return
        if (!message.isPendingSend && !message.isFailedSend) return

        serverCheckStarted = true
        viewModelScope.launch {
            _uiState.update { it.copy(isServerCheckLoading = true) }
            val presence = resolveServerPresence(
                existsOnServer = {
                    driveFileProvider.getFileHeaderByUid(chatTargetDrive.alias, message.id) != null
                },
                onError = { e ->
                    Logger.w(e) { "MessageInfo: server presence check failed for uniqueId=${message.id}" }
                },
            )
            _uiState.update { it.copy(serverPresence = presence, isServerCheckLoading = false) }
            recomputeSendStatus()
        }
    }

    fun onUiAction(action: MessageInfoUiAction) {
        when (action) {
            is MessageInfoUiAction.BackClicked -> _events.trySend(MessageInfoUiEvent.Back)
            is MessageInfoUiAction.RetryClicked -> retry()
            is MessageInfoUiAction.TryNowClicked -> tryNow()
        }
    }

    /** Reset the queued item's backoff so it runs immediately; [follow] shows how it goes. */
    private fun tryNow() {
        val state = _uiState.value
        val message = state.message ?: return
        if (!state.canTryNow) return
        _uiState.update { it.copy(isTryingNow = true, canTryNow = false, nextAttemptAtMs = UnixTimeUtc.now().milliseconds) }
        viewModelScope.launch {
            try {
                // Resolve the whole blocked chain, not just this row: reclaims a dead
                // (stale checked-out) blocker and resets every still-pending ancestor
                // so the chain drains in order and this message can finally send.
                outboxSync.runNowResolvingDependencies(chatTargetDrive.alias, message.id)
            } finally {
                _uiState.update { it.copy(isTryingNow = false) }
            }
            refresh(message.id)
        }
    }

    private fun retry() {
        val state = _uiState.value
        val message = state.message ?: return
        val mode = state.retryMode ?: return
        _uiState.update { it.copy(isRetrying = true) }
        recomputeSendStatus()
        // Undispatched: a send again's request is under way, and no longer cancelled, before the screen can close.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (mode == RetryMode.SendAgain) delivery?.let { sendAgain(it) } else retryFailedSend(message)
            } finally {
                _uiState.update { it.copy(isRetrying = false) }
                recomputeSendStatus()
            }
        }
    }

    /**
     * Re-enqueue the failed send via [ChatMessageSenderService.resendMessage]
     * (create vs update is decided there by a fresh server check). On a refused retry
     * the Failed state is restored from the (unchanged) local tags and the reason
     * surfaces as a one-time snackbar event.
     */
    private suspend fun retryFailedSend(message: MessageUiModel) {
        when (val outcome = chatMessageSenderService.resendMessage(message.id)) {
            ResendOutcome.EnqueuedCreate,
            ResendOutcome.EnqueuedUpdate,
            ResendOutcome.AlreadyQueued -> {
                Logger.i { "MessageInfo: retry enqueued ($outcome) uniqueId=${message.id}" }
                // Before isRetrying clears, or the old Failed state shows for a moment.
                refresh(message.id)
            }

            ResendOutcome.UnrecoverableMedia ->
                _events.trySend(MessageInfoUiEvent.RetryFailed(MR.string.msg_retry_media_unavailable))

            is ResendOutcome.Failed -> {
                Logger.w(outcome.error) { "MessageInfo: retry failed uniqueId=${message.id}" }
                _events.trySend(MessageInfoUiEvent.RetryFailed(MR.string.msg_retry_failed))
            }
        }
    }
}
