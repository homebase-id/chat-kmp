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
import id.homebase.resources.MR
import id.homebase.resources.error_delivery_failed
import id.homebase.resources.msg_retry_failed
import id.homebase.resources.msg_retry_media_unavailable
import id.homebase.resources.msg_send_again_failed
import id.homebase.resources.msg_send_again_not_queued
import id.homebase.resources.msg_send_again_refused
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

    // Same one-shot guard for the outbox-row read (Queued / Try-now display).
    private var outboxReadStarted = false

    private var delivery: MessageDelivery? = null
    private var deliveryFollower: Job? = null

    init {
        viewModelScope.launch {
            ownerSessionRepository.user.collect { session ->
                _uiState.update { it.copy(ownerSession = session) }
                recomputeSendStatus()
                startServerCheckIfNeeded()
                startOutboxReadIfNeeded()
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
                startOutboxReadIfNeeded()

                message?.let { startDelivery(it) }

                // Load reactions
                viewModelScope.launch {
                    try {
                        val messageId = message?.id ?: return@launch
                        val rawReactions = chatMessageActionService.getReactions(messageId)
                        val reactions = rawReactions.map { reaction ->
                            val displayName = contactService.resolveByOdinId(reaction.odinId).name
                            ReactionUiModel(
                                odinId = reaction.odinId.domainName,
                                displayName = displayName,
                                emoji = reaction.emoji,
                            )
                        }
                        _uiState.update {
                            it.copy(
                                reactions = reactions,
                                isReactionsLoading = false,
                            )
                        }
                    } catch (e: Exception) {
                        _uiState.update { it.copy(isReactionsLoading = false) }
                    }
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

    private fun startDelivery(message: MessageUiModel) {
        val delivery = MessageDelivery(
            readHistory = {
                driveFileProvider.getTransferHistory(chatTargetDrive.alias, message.fileId)?.history?.results.orEmpty()
            },
            sendsToRetry = { chatMessageSenderService.sendsToRetry(message.conversationId, it) },
            send = { failed, queued -> chatMessageSenderService.sendAgain(message, failed, queued) },
            onFailure = ::reportSendAgainFailure,
        )
        this.delivery = delivery
        viewModelScope.launch {
            delivery.state.collect(::showDelivery)
        }
        viewModelScope.launch { delivery.load() }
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

    private suspend fun sendAgain(message: MessageUiModel, delivery: MessageDelivery) {
        if (deliveryFollower == null) {
            // From the first send again until the screen closes.
            deliveryFollower = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                chatMessageStream.messageChanges(message.id).conflate().collect { followDelivery(message, delivery) }
            }
        }
        delivery.sendAgain()
        showDelivery(delivery.state.value)
    }

    private suspend fun followDelivery(message: MessageUiModel, delivery: MessageDelivery) {
        try {
            chatMessageStream.getMessage(message.id)?.let { fresh -> _uiState.update { it.copy(message = fresh) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "MessageInfo: message not re-read uniqueId=${message.id}" }
        }
        delivery.load()
    }

    private fun reportSendAgainFailure(failure: SendAgainFailure) {
        val event = when (failure) {
            is SendAgainFailure.NotSent -> {
                Logger.w(failure.error) { "MessageInfo: send again failed uniqueId=${messageInfo.messageId}" }
                MessageInfoUiEvent.RetryFailed(MR.string.msg_send_again_failed, listOf(failure.error.failureReason()))
            }

            is SendAgainFailure.NotQueued ->
                MessageInfoUiEvent.RetryFailed(MR.string.msg_send_again_not_queued, listOf(names(failure.recipients)))

            is SendAgainFailure.Refused -> {
                val status = failure.entries.map { it.latestTransferStatus }.distinct().singleOrNull()
                val reason = status?.toErrorDetailRes() ?: MR.string.error_delivery_failed
                MessageInfoUiEvent.RetryFailed(
                    MR.string.msg_send_again_refused,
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
            val isOwn = message.isAuthoredBy(state.ownerSession?.odinId)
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
            )
            // The outbox row (when present) overrides the tag/server view —
            // a queued item is "still sending", whatever the tags claim — but a
            // delivered message can still carry a dead/lingering row (handled in
            // retryUiState, which keeps the settled status + offers Try-now).
            val nowMs = UnixTimeUtc.now().milliseconds
            val row = state.outboxRow.takeIf { isOwn }
            val overlay = retryUiState(
                base = result,
                inOutbox = row != null,
                isCheckedOut = row?.isCheckedOut == true,
                isActivelyUploading = row?.isActivelyUploading == true,
                nextRunTimeRaw = row?.nextRunTime,
                nowMs = nowMs,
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
                canTryNow = overlay.canTryNow,
                nextAttemptInMinutes = overlay.nextAttemptInMinutes,
                // Show the attempt counter for ANY queued row — including a
                // never-yet-attempted one (offline / first attempt) — so it isn't
                // blank exactly when a message is stuck waiting to send.
                attemptNumber = effective?.let { (it.checkOutCount + 1).toInt() },
                nextAttemptAtMs = effective?.let { nextAttemptDeadlineMs(it.isCheckedOut, it.nextRunTime) },
                waitingOnEarlierMessage = waiting,
                stuckReason = effective?.lastError,
                storageFull = effective?.storageFull == true,
                blockingRow = state.blockingRow,
                isCheckedOut = effective?.isCheckedOut == true,
                isActivelyUploading = effective?.isActivelyUploading == true,
                // Offline only matters while something is actually queued.
                outboxIsOffline = row != null && !outboxSync.isCurrentlyOnline(),
                hasLingeringOutboxRow = row != null &&
                    (overlay.sendState == OutgoingSendState.Sent ||
                        overlay.sendState == OutgoingSendState.DeliveryFailed),
            )
        }
    }

    /**
     * One-shot read of the message's pending outbox row at open (own message
     * still pending or failed only). A row means the send is queued/backed-off:
     * the screen shows Queued + "next attempt in ~N min" + Try now instead of
     * the bare Sending spinner or a Retry that would be a no-op.
     */
    private fun startOutboxReadIfNeeded() {
        if (outboxReadStarted) return
        val state = _uiState.value
        val message = state.message ?: return
        if (!message.isAuthoredBy(state.ownerSession?.odinId)) return
        // Always read the row for an own message — NOT only when the tag says
        // pending/failed. A delivered (Sent/Read) message can still carry a
        // dead/zombie outbox row that strands later messages; gating on the tag
        // hid it entirely. If no row exists this is a cheap no-op.

        outboxReadStarted = true
        viewModelScope.launch { refreshOutboxRow() }
    }

    private suspend fun refreshOutboxRow() {
        val message = _uiState.value.message ?: return
        val row = outboxSync.pendingRowSnapshot(chatTargetDrive.alias, message.id)
        // When this row is blocked on an earlier message, fetch that blocker's
        // own row so the UI can report its real state (checked-out/stuck,
        // attempt, countdown) rather than a bare "waiting".
        val blocker = if (row?.dependencyPending == true) {
            outboxSync.blockingRowSnapshot(chatTargetDrive.alias, message.id)
        } else {
            null
        }
        _uiState.update { it.copy(outboxRow = row, blockingRow = blocker) }
        recomputeSendStatus()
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
        val isOwn = message.isAuthoredBy(state.ownerSession?.odinId)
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

    /**
     * Reset the queued item's backoff so it runs immediately
     * ([OutboxSync.runNow]). Optimistically collapses the wait to "shortly";
     * one delayed re-read then settles the row's real state (usually gone →
     * back to the plain tag-derived status). No polling loop — the screen is
     * a snapshot, not a live monitor.
     */
    private fun tryNow() {
        val state = _uiState.value
        val message = state.message ?: return
        if (!state.canTryNow) return
        _uiState.update { it.copy(canTryNow = false, nextAttemptInMinutes = 0L) }
        viewModelScope.launch {
            // Resolve the whole blocked chain, not just this row: reclaims a dead
            // (stale checked-out) blocker and resets every still-pending ancestor
            // so the chain drains in order and this message can finally send.
            outboxSync.runNowResolvingDependencies(chatTargetDrive.alias, message.id)
            delay(POST_TRY_NOW_REFRESH_MS)
            refreshOutboxRow()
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
                if (mode == RetryMode.SendAgain) delivery?.let { sendAgain(message, it) } else retryFailedSend(message)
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
                // Refresh so the swapped tags (failed→pending) and the fresh
                // outbox row drive any later recompute instead of the stale
                // Failed snapshot.
                val refreshed = chatMessageStream.getMessage(message.id)
                _uiState.update { it.copy(message = refreshed ?: it.message) }
                refreshOutboxRow()
            }

            ResendOutcome.UnrecoverableMedia ->
                _events.trySend(MessageInfoUiEvent.RetryFailed(MR.string.msg_retry_media_unavailable))

            is ResendOutcome.Failed -> {
                Logger.w(outcome.error) { "MessageInfo: retry failed uniqueId=${message.id}" }
                _events.trySend(MessageInfoUiEvent.RetryFailed(MR.string.msg_retry_failed))
            }
        }
    }

    private companion object {
        /** Single post-Try-now settle re-read — long enough for a fast send to
         *  drain the row, short enough to feel responsive. */
        const val POST_TRY_NOW_REFRESH_MS = 3_000L
    }
}
