package id.homebase.chat.messageinfo

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.common.OdinId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SendAgainFailure {
    data class NotSent(val recipients: List<OdinId>, val error: Throwable) : SendAgainFailure
    data class NotQueued(val recipients: List<OdinId>) : SendAgainFailure
    data class Refused(val entries: List<RecipientTransferHistoryEntry>) : SendAgainFailure
}

/** Who has a message my server sent out, as its history says, and sending it again to those who don't. */
internal class MessageDelivery(
    private val readHistory: suspend () -> List<RecipientTransferHistoryEntry>,
    private val sendsToRetry: suspend (List<RecipientTransferHistoryEntry>) -> List<RecipientTransferHistoryEntry>,
    /** Tells whom it was queued for as it goes, so those before a failure count. */
    private val send: suspend (List<RecipientTransferHistoryEntry>, queued: (Set<OdinId>) -> Unit) -> Unit,
    private val onFailure: (SendAgainFailure) -> Unit,
) {
    data class State(
        val history: List<RecipientTransferHistoryEntry> = emptyList(),
        val toRetry: List<RecipientTransferHistoryEntry> = emptyList(),
        val isLoading: Boolean = true,
        val loadFailed: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val loading = Mutex()

    /** Those a send again hasn't ended for yet. */
    private var awaited: Set<OdinId> = emptySet()

    private var isSending = false
    private var timesQueued = 0

    /** With [keepShown] a failed read isn't reported while there is a history to show. */
    suspend fun load(keepShown: Boolean = false) = loading.withLock {
        val queuedBefore = timesQueued
        try {
            val history = readHistory()
            val toRetry = sendsToRetry(history)
            // From before a send again, which reads once more when it's done.
            if (timesQueued != queuedBefore) return@withLock
            _state.update { it.copy(history = history, toRetry = toRetry, isLoading = false, loadFailed = false) }
            val ended = history.filter { !it.isInOutbox && it.odinId in awaited }
            awaited = awaited - ended.map { it.odinId }.toSet()
            val refused = ended.filter { it.hasFailed }
            if (refused.isNotEmpty()) onFailure(SendAgainFailure.Refused(refused))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = TAG) { "transfer history not read" }
            _state.update { it.copy(isLoading = false, loadFailed = it.loadFailed || !keepShown || it.history.isEmpty()) }
        }
    }

    suspend fun sendAgain() {
        val failed = _state.value.toRetry
        if (failed.isEmpty() || isSending) return
        isSending = true
        try {
            try {
                var notQueued = failed.map { it.odinId }
                send(failed) { queued ->
                    notQueued = notQueued - queued
                    markQueued(queued)
                }
                if (notQueued.isNotEmpty()) onFailure(SendAgainFailure.NotQueued(notQueued))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, tag = TAG) { "send again broke off" }
                load()
                // My server may have taken it although its answer was lost: its history tells.
                val recipients = failed.map { it.odinId }
                awaited = awaited + _state.value.history.filter { it.isInOutbox && it.odinId in recipients }.map { it.odinId }
                val left = _state.value.toRetry.map { it.odinId }.filter { it in recipients }
                if (left.isNotEmpty()) onFailure(SendAgainFailure.NotSent(left, e))
                return
            }
            load()
        } finally {
            isSending = false
        }
    }

    // So a failed read after the send can't offer them again.
    private fun markQueued(queued: Set<OdinId>) {
        timesQueued++
        awaited = awaited + queued
        _state.update { state ->
            state.copy(
                history = state.history.map { if (it.odinId in queued) it.copy(isInOutbox = true) else it },
                toRetry = state.toRetry.filterNot { it.odinId in queued },
            )
        }
    }

    private val RecipientTransferHistoryEntry.odinId get() = OdinId(recipient)

    private companion object {
        const val TAG = "MessageDelivery"
    }
}
