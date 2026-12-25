package id.homebase.chat.messageinfo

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
    data class NotSent(val error: Throwable) : SendAgainFailure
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

    suspend fun load() = loading.withLock {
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
        } catch (_: Exception) {
            _state.update { it.copy(isLoading = false, loadFailed = true) }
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
                onFailure(SendAgainFailure.NotSent(e))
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
}
