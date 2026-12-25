package id.homebase.chat.messageinfo

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.StringResource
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

    // Guards the one-shot server existence check so a session arriving after the
    // message (or vice-versa) can't kick it twice.
    private var serverCheckStarted = false

    // Same one-shot guard for the outbox-row read (Queued / Try-now display).
    private var outboxReadStarted = false

    private var deliveryFollower: Job? = null

    /** Those a send again hasn't ended for yet. */
    private var sentAgainTo: Set<String> = emptySet()

    // One history read at a time and none during a send again, so an older answer never replaces a newer one.
    private val deliveryLock = Mutex()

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

                viewModelScope.launch { message?.let { loadTransferHistory(it) } }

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

    private suspend fun loadTransferHistory(message: MessageUiModel) = deliveryLock.withLock {
        try {
            val history = driveFileProvider.getTransferHistory(chatTargetDrive.alias, message.fileId)
                ?.history?.results.orEmpty()
            val recipients = history.map { entry ->
                RecipientStatusUiModel(
                    odinId = entry.recipient,
                    displayName = contactService.resolveByOdinId(OdinId(entry.recipient)).name,
                    deliveryStatus = entry.toChatDeliveryStatus(),
                    errorDetailRes = entry.latestTransferStatus.toErrorDetailRes(),
                )
            }
            val sendsToRetry = chatMessageSenderService.sendsToRetry(message.conversationId, history)
            _uiState.update {
                it.copy(
                    recipients = recipients,
                    sendsToRetry = sendsToRetry,
                    isTransferHistoryLoading = false,
                    transferHistoryFailed = false,
                )
            }
            reportSentAgain(history)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(isTransferHistoryLoading = false, transferHistoryFailed = true) }
        }
        recomputeSendStatus()
    }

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
                canSendAgain = state.sendsToRetry.isNotEmpty(),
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
            is MessageInfoUiAction.BackClicked -> _uiState.update { it.copy(uiEvent = MessageInfoUiEvent.Back) }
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
        _uiState.update { it.copy(sendState = OutgoingSendState.Sending, retryMode = null) }
        if (mode == RetryMode.SendAgain) sendAgain(message, state.sendsToRetry) else retryFailedSend(message)
    }

    /**
     * Re-enqueue the failed send via [ChatMessageSenderService.resendMessage]
     * (create vs update is decided there by a fresh server check). On a refused retry
     * the Failed state is restored from the (unchanged) local tags and the reason
     * surfaces as a one-time snackbar event.
     */
    private fun retryFailedSend(message: MessageUiModel) {
        viewModelScope.launch {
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
                    revertRetryWithError(MR.string.msg_retry_media_unavailable)

                is ResendOutcome.Failed -> {
                    Logger.w(outcome.error) { "MessageInfo: retry failed uniqueId=${message.id}" }
                    revertRetryWithError(MR.string.msg_retry_failed)
                }
            }
        }
    }

    private fun sendAgain(message: MessageUiModel, failed: List<RecipientTransferHistoryEntry>) {
        followDelivery(message)
        viewModelScope.launch {
            try {
                deliveryLock.withLock {
                    chatMessageSenderService.sendAgain(message, failed)
                    sentAgainTo = failed.mapTo(mutableSetOf()) { it.recipient }
                }
                loadTransferHistory(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e) { "MessageInfo: send again failed uniqueId=${message.id}" }
                revertRetryWithError(MR.string.msg_send_again_failed, e.failureReason())
            }
        }
    }

    private fun reportSentAgain(history: List<RecipientTransferHistoryEntry>) {
        val settled = history.filter { !it.isInOutbox && it.recipient in sentAgainTo }
        sentAgainTo = sentAgainTo - settled.mapTo(mutableSetOf()) { it.recipient }
        val status = settled.firstOrNull { it.hasFailed }?.latestTransferStatus ?: return
        val reason = FailureReason.Known(status.toErrorDetailRes() ?: MR.string.error_delivery_failed)
        _uiState.update { it.copy(uiEvent = MessageInfoUiEvent.RetryFailed(MR.string.msg_send_again_failed, reason)) }
    }

    /** From the first send again until the screen closes, the message and its recipients' statuses follow its changes. */
    private fun followDelivery(message: MessageUiModel) {
        if (deliveryFollower != null) return
        deliveryFollower = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            chatMessageStream.messageBatches(message.id).conflate().collect {
                chatMessageStream.getMessage(message.id)?.let { fresh -> _uiState.update { it.copy(message = fresh) } }
                loadTransferHistory(message)
            }
        }
    }

    private fun revertRetryWithError(messageRes: StringResource, reason: FailureReason? = null) {
        // Nothing was sent (still failed) — recompute restores the failed state + canRetry.
        recomputeSendStatus()
        _uiState.update { it.copy(uiEvent = MessageInfoUiEvent.RetryFailed(messageRes, reason)) }
    }

    fun eventConsumed() {
        _uiState.update { it.copy(uiEvent = null) }
    }

    private companion object {
        /** Single post-Try-now settle re-read — long enough for a fast send to
         *  drain the row, short enough to feel responsive. */
        const val POST_TRY_NOW_REFRESH_MS = 3_000L
    }
}
