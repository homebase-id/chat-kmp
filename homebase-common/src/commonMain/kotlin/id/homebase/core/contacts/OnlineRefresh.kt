package id.homebase.core.contacts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val WAIT_FOR_ONLINE = 5.seconds

/**
 * Reads a list from the server each time the live connection comes up, which brings what changes after that. The first
 * read waits for it too: one before it would only be done again.
 */
internal class OnlineRefresh(private val scope: CoroutineScope, private val isOnline: () -> Boolean, private val refresh: suspend () -> Unit) {
    private val asked = MutableStateFlow(false)
    private var starting: Job? = null
    private var running: Job? = null
    private var isRunningOnline = false

    /** Shows what's [saved], then reads as soon as there's a live connection, or after [WAIT_FOR_ONLINE] without one. */
    fun start(saved: suspend () -> Unit) {
        if (starting != null) return
        starting = scope.launch {
            saved()
            if (!isOnline()) withTimeoutOrNull(WAIT_FOR_ONLINE) { asked.first { it } }
            if (!asked.value) refreshUnlessRunning()
        }
    }

    /** For a reason of its own to read; the first read, when that's still to come, will do. */
    fun refreshIfAsked() {
        if (asked.value) refreshUnlessRunning()
    }

    /** One begun before the live connection came up is started again: it may hang, and hasn't seen what came since. */
    fun refreshUnlessRunning() {
        asked.value = true
        val online = isOnline()
        if (running?.isActive == true && (isRunningOnline || !online)) return
        running?.cancel()
        isRunningOnline = online
        running = scope.launch { refresh() }
    }

    fun reset() {
        starting?.cancel()
        starting = null
        running?.cancel()
        running = null
        asked.value = false
    }
}
