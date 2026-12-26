package id.homebase.core.contacts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val WAIT_FOR_ONLINE = 5.seconds
private val TIME_TO_FINISH = 10.seconds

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
    private val isConnected = MutableStateFlow(false)
    private val asks = MutableStateFlow(0)
    private val job = MutableStateFlow<Job?>(null)

    fun start() {
        val fresh = scope.launch(start = CoroutineStart.LAZY) {
            showSaved()
            if (!isOnline()) withTimeoutOrNull(WAIT_FOR_ONLINE) { isConnected.first { it } }
            var read: Job? = null
            var answered: Int? = null
            while (true) {
                asks.first { it != answered }
                // Time to finish on a connection that comes and goes; one that hangs is given up.
                withTimeoutOrNull(TIME_TO_FINISH) { read?.join() }
                read?.cancelAndJoin()
                answered = asks.value
                read = launch { refresh() }
            }
        }
        val last = job.value
        val isRunning = last != null && !last.isCompleted
        if (!isRunning && job.compareAndSet(last, fresh)) fresh.start() else fresh.cancel()
    }

    fun connected() {
        again()
        isConnected.value = true
        start()
    }

    /** Reads again, or lets the first read do when that's still to come. */
    fun again() = asks.update { it + 1 }

    fun reset() {
        job.getAndUpdate { null }?.cancel()
        isConnected.value = false
    }
}
