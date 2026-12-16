package id.homebase.photobase.backup

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** The time a trigger allows a run; null [limit] means until the work is done (foreground). */
class BackupBudget(limit: Duration?, timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    private val deadline: ComparableTimeMark? = limit?.let { timeSource.markNow() + it }

    val remaining: Duration
        get() = deadline?.let { -it.elapsedNow() } ?: Duration.INFINITE

    val isExpired: Boolean
        get() = remaining <= Duration.ZERO
}

enum class BackupTrigger {
    Foreground, UserRequested, MediaChanged, Periodic, Overnight, Push, BackgroundRefresh, BackgroundProcessing, Continuation;

    /** A push proves the schedule exists, and new photos and continuations come too often to ask the server each time. */
    val restoresPushSchedule: Boolean get() = this != Push && this != MediaChanged && this != Continuation
}

data class BackupRunRequest(
    val trigger: BackupTrigger,
    val budget: BackupBudget,
    /** Ignore the checkpoint this once: after an iOS background launch deltas can miss assets. */
    val forceFullScan: Boolean = false,
    /** Full scan if a background launch since the last one asked for it: after one, deltas can miss assets. */
    val rescanIfWoken: Boolean = false,
) {
    private val isWake: Boolean
        get() = trigger == BackupTrigger.Push || trigger == BackupTrigger.BackgroundRefresh

    /**
     * An iOS wake, about 25 seconds: photos hashed further ahead aren't sent before it ends, and their exports are gone
     * by the next one. Android's push runs get a worker's minutes.
     */
    val hashesOneAhead: Boolean = isWake && budget.remaining <= SHORT_WAKE

    /** An iCloud download often won't fit a push or refresh window. */
    val mayDownloadFromCloud: Boolean
        get() = !isWake

    /** The user has the app open. */
    val isInteractive: Boolean
        get() = trigger == BackupTrigger.Foreground || trigger == BackupTrigger.UserRequested

    private companion object {
        val SHORT_WAKE = 1.minutes
    }
}
