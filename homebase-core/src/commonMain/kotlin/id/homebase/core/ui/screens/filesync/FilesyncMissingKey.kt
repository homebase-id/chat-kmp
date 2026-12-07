package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.drives.isMissingDriveKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * What a listing does when it failed for want of the drive's key: the key store learns a drive is locked, or gets its
 * key, only when it next reads the app's grants, so they are read now, once a failure. [reread] says whether this
 * device then opens the drive; [onOpened] lists the folder again.
 */
internal class MissingKeyRead(
    private val scope: CoroutineScope,
    private val reread: suspend () -> Boolean,
    private val onOpened: () -> Unit,
) {
    private var asked = false

    /** A load that worked, or the user asking again, allows the next read. */
    fun reset() {
        asked = false
    }

    /** Waits up to [wait] for the read, which runs on to its end either way: cut short, nothing would say to sign in. */
    suspend fun read(failure: Throwable, wait: Duration) {
        if (asked || !failure.isMissingDriveKey()) return
        asked = true
        val read = scope.launch { if (reread()) onOpened() }
        withTimeoutOrNull(wait) { read.join() }
    }
}
