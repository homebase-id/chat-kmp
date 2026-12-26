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
    private val hasRead = MutableStateFlow(false)
    private var first: Job? = null
    private var running: Job? = null

    /** Shows what's [saved], then reads as soon as there's a live connection, or after [WAIT_FOR_ONLINE] without one. */
    fun start(saved: suspend () -> Unit) {
        if (first != null) return
        first = scope.launch {
            saved()
            if (!isOnline()) withTimeoutOrNull(WAIT_FOR_ONLINE) { hasRead.first { it } }
            if (!hasRead.value) launch()
        }
    }

    /** One that's running is left to finish. */
    fun launch() {
        hasRead.value = true
        if (running?.isActive == true) return
        running = scope.launch { refresh() }
    }

    fun reset() {
        first?.cancel()
        first = null
        running?.cancel()
        running = null
        hasRead.value = false
    }
}
