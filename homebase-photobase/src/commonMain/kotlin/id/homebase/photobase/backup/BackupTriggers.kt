package id.homebase.photobase.backup

import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.uuid.Uuid

class BatteryGuidance(val openSettings: () -> Unit)

/**
 * What a platform can do to run backup while the app isn't open.
 *
 * Contract for every implementation:
 * - [rearm] with a disabled [BackupSettings] cancels everything it armed. Otherwise it's idempotent,
 *   and called at every run's start and end and at process start.
 * - [onWake] returns promptly on a platform that moves the work elsewhere, or calls [run] within [remaining].
 * - [startUserRequestedRun] returns false when the platform has nothing better than the caller
 *   running in the open app. Otherwise it has arranged the run, using [runInApp] or its own way.
 * - [keepAppRunningForVideo] is called on the main thread as the app is left: true when the platform has arranged to
 *   call [PhotoBackupController.holdAppForVideo] and keep the process running while it waits (Android 14+: a job that
 *   starts only once there's a network), false where it can't (Android below 14, iOS), and the run is then cancelled.
 *   Until the hold starts nothing keeps the app running, and a budgeted background run stops the video and goes on.
 *   [stopKeepingAppRunning], from any thread, withdraws it, started or still waiting.
 * - [takeVideoHeldWhenKilled], once per process before its first run, returns the video the last process was held for when it ended, unless
 *   it ended in a crash, and forgets it: that attempt isn't counted as a crashed prepare. Android reads the exit reason
 *   (a crash, native crash or ANR keeps the count). Null where nothing is held: iOS.
 * - A "Back up now" still waiting for its network follows the Wi-Fi only setting [rearm] is given; one already running
 *   is left as it is. Only Android 14+ has one waiting, and refuses the change from the background: the next [rearm] in
 *   the open app applies it. Below 14 and on iOS the open app or a BGContinuedProcessingTask runs it at once.
 * - [batteryGuidance] is null where there's nothing to advise.
 */
interface BackupTriggers : BackupScheduler {
    /** The change history can miss photos added during a background launch, so the next foreground run lists everything. */
    val rescansAfterBackgroundWake: Boolean get() = false

    /** A chat push is also a chance to check for photos, for a platform short of other wake-ups. */
    val usesOtherPushes: Boolean get() = false

    suspend fun onWake(remaining: Duration, run: suspend (BackupRunRequest) -> Unit)

    fun startUserRequestedRun(settings: BackupSettings, progress: Flow<Float>, runInApp: suspend () -> Unit): Boolean

    fun keepAppRunningForVideo(settings: BackupSettings, video: Uuid): Boolean

    fun stopKeepingAppRunning()

    fun takeVideoHeldWhenKilled(): Uuid?

    fun batteryGuidance(): BatteryGuidance?
}
