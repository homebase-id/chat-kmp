package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.drives.isMissingDriveKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The key store learns a drive is locked, or gets its key, only when it next reads the app's grants: a listing that failed for want of the key has them read, once a failure. */
internal class MissingKeyRead(
    private val scope: CoroutineScope,
    private val reread: () -> Deferred<Boolean>,
    private val wait: Duration = 5.seconds,
    private val onOpened: () -> Unit,
) {
    private var asked = false
    private var reading: Job? = null

    /** A load that worked, or the user asking again, allows the next read. */
    fun reset() {
        asked = false
    }

    /** [knownLocked]: the screen says so already and lists again by itself when the key comes; otherwise the spinner waits, briefly, to learn which it is. */
    suspend fun read(failure: Throwable, knownLocked: Boolean) {
        if (!failure.isMissingDriveKey()) return
        val running = reading?.takeIf { it.isActive } ?: run {
            if (asked) return
            asked = true
            val read = reread()
            scope.launch { if (read.await() && !knownLocked) onOpened() }.also { reading = it }
        }
        if (!knownLocked) withTimeoutOrNull(wait) { running.join() }
    }
}
