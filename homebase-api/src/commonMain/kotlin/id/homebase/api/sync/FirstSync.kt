package id.homebase.api.sync

import id.homebase.api.client.FailureKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * What a screen with nothing to show may say about a drive that syncs once its app is opened: loading, a failure, or
 * that it's empty. [Ended] for every other drive.
 */
sealed interface FirstSync {
    /** Not mounted here: its app isn't turned on, or is being turned on. */
    data object NotMounted : FirstSync

    /** No round has completed: one runs, or waits for the app to open or the connection. */
    data object Running : FirstSync

    data class Failed(val reason: FailureKind) : FirstSync

    data object Ended : FirstSync

    val unfinished: Boolean get() = this == Running || this is Failed
}

/** One answer for several drives: what still loads comes first, then what failed. */
fun Iterable<FirstSync>.together(): FirstSync =
    firstOrNull { it == FirstSync.Running } ?: firstOrNull { it is FirstSync.Failed } ?: firstOrNull { it == FirstSync.NotMounted } ?: FirstSync.Ended

/**
 * [read] runs before an [FirstSync.Ended] that comes after anything else, so a screen that hears it holds what the sync
 * wrote. [known]: what the caller took it to be before this flow is heard.
 */
fun Flow<FirstSync>.onceRead(known: FirstSync? = null, read: suspend () -> Unit): Flow<FirstSync> = flow {
    var last = known
    collect { now ->
        if (now == FirstSync.Ended && last != null && last != FirstSync.Ended) read()
        last = now
        emit(now)
    }
}
