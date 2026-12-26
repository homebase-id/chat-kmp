package id.homebase.core.contacts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val WAIT_FOR_ONLINE = 5.seconds

/**
 * Shows what's saved, then reads it from the server each time the live connection comes up, which brings what changes
 * after that. The first read waits for it too: one before it would only be done again.
 */
internal class OnlineRefresh(
    private val scope: CoroutineScope,
    private val isOnline: () -> Boolean,
    private val showSaved: suspend () -> Unit,
    private val refresh: suspend () -> Unit,
) {
    private val connects = MutableStateFlow(0)
    private val asks = MutableStateFlow(0)
    private val job = MutableStateFlow<Job?>(null)

    fun start() {
        val fresh = scope.launch(start = CoroutineStart.LAZY) {
            showSaved()
            if (!isOnline()) withTimeoutOrNull(WAIT_FOR_ONLINE) { connects.first { it > 0 } }
            // A read still running is started again: it may hang, or have been asked too early.
            combine(connects, asks, ::Pair).collectLatest { refresh() }
        }
        if (job.compareAndSet(null, fresh)) fresh.start() else fresh.cancel()
    }

    fun connected() {
        connects.update { it + 1 }
        start()
    }

    /** Reads again, or lets the first read do when that's still to come. */
    fun again() = asks.update { it + 1 }

    fun reset() {
        job.getAndUpdate { null }?.cancel()
        connects.value = 0
    }
}
