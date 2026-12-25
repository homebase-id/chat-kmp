package id.homebase.chat.messageinfo

import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.client.drives.files.TransferStatus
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
    data class Refused(val status: TransferStatus) : SendAgainFailure
}

/** Who has a message my server sent out, as its history says, and sending it again to those who don't. */
internal class MessageDelivery(
    private val readHistory: suspend () -> List<RecipientTransferHistoryEntry>,
    private val sendsToRetry: suspend (List<RecipientTransferHistoryEntry>) -> List<RecipientTransferHistoryEntry>,
    /** Answers whom it was queued for. */
    private val send: suspend (List<RecipientTransferHistoryEntry>) -> Set<OdinId>,
    private val onFailure: (SendAgainFailure) -> Unit,
) {
    data class State(
        val history: List<RecipientTransferHistoryEntry> = emptyList(),
        val toRetry: List<RecipientTransferHistoryEntry> = emptyList(),
        val isSendingAgain: Boolean = false,
        val isLoading: Boolean = true,
        val loadFailed: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val loading = Mutex()

    /** Those a send again hasn't ended for yet. */
    private var awaited: Set<OdinId> = emptySet()

    suspend fun load() = loading.withLock {
        // Taken before the read: one under way when a send again starts knows nothing of it.
        val awaitedHere = awaited
        try {
            val history = readHistory()
            val toRetry = sendsToRetry(history)
            _state.update { it.copy(history = history, toRetry = toRetry, isLoading = false, loadFailed = false) }
            val ended = history.filter { !it.isInOutbox && it.odinId in awaitedHere }
            awaited = awaited - ended.map { it.odinId }.toSet()
            ended.firstOrNull { it.hasFailed }?.let { onFailure(SendAgainFailure.Refused(it.latestTransferStatus)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update { it.copy(isLoading = false, loadFailed = true) }
        }
    }

    suspend fun sendAgain() {
        val failed = _state.value.toRetry
        if (failed.isEmpty() || _state.value.isSendingAgain) return
        _state.update { it.copy(isSendingAgain = true) }
        try {
            try {
                val queued = send(failed)
                awaited = awaited + queued
                markQueued(queued)
                val notQueued = failed.map { it.odinId } - queued
                if (notQueued.isNotEmpty()) onFailure(SendAgainFailure.NotQueued(notQueued))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(SendAgainFailure.NotSent(e))
            }
            load()
        } finally {
            _state.update { it.copy(isSendingAgain = false) }
        }
    }

    // So a failed read after the send can't offer them again.
    private fun markQueued(queued: Set<OdinId>) = _state.update { state ->
        state.copy(
            history = state.history.map { if (it.odinId in queued) it.copy(isInOutbox = true) else it },
            toRetry = state.toRetry.filterNot { it.odinId in queued },
        )
    }

    private val RecipientTransferHistoryEntry.odinId get() = OdinId(recipient)
}
