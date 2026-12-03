package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.photobase.PhotobaseConfigFile
import kotlin.concurrent.Volatile
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the app and the settings screen ask of backup. Null [run] where backup doesn't exist: desktop and web. */
class PhotoBackupController(
    private val run: PhotoBackupRun?,
    private val settingsStore: BackupSettingsStore,
    private val pushSchedule: BackupPushSchedule,
    private val configFile: PhotobaseConfigFile,
    private val results: BackupOutboxResults,
    private val triggers: BackupTriggers?,
    private val scope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private var foregroundJob: Job? = null
    // The foreground job while it only waits out a pause: anything that would start a run replaces it.
    @Volatile private var waitingJob: Job? = null
    private val runGoingInApp: Job? get() = foregroundJob?.takeIf { it.isActive && it !== waitingJob }
    // Set when the app first opens: every foreground run, whoever starts it, waits out what is left.
    private var runNotBefore: TimeMark? = null
    @Volatile private var runStarted = false
    // Waits out a run under way when the key arrived; leaving the app, a logout or a new sign-in drops it.
    private var afterKeyJob: Job? = null

    private var inForeground = false

    init {
        run?.let { scope.launch { it.followLedger() } }
    }

    val isSupported: Boolean get() = run != null

    val status: StateFlow<BackupStatus>? get() = run?.status

    val settings: StateFlow<BackupSettings> get() = settingsStore.settings

    /** Off for sure: stored as off, not a failed read showing the defaults. */
    val isSurelyOff: Boolean get() = !settingsStore.settings.value.enabled && !settingsStore.readFailed

    /** [runAfter]: the first opening shows its first screens first; leaving before then cancels the run. */
    fun onAppForeground(runAfter: Duration = Duration.ZERO) {
        inForeground = true
        if (runNotBefore == null && runAfter > Duration.ZERO) runNotBefore = timeSource.markNow() + runAfter
        val run = run ?: return
        if (runGoingInApp != null) return
        val settings = settingsStore.settings.value
        if (!settings.enabled) {
            scope.launch { run.refreshStatus() }
            return
        }
        runStarted = false
        runInApp(run) {
            runNotBefore?.let { delay(-it.elapsedNow()) }
            runStarted = true
            launch { pushSchedule.ensure(adoptSharedInterval()) }
            val fullScan = triggers?.rescansAfterBackgroundWake == true && run.takeWokenInBackground()
            BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null), forceFullScan = fullScan)
        }
    }

    /** Replaces a job only waiting out a pause; leaving the app cancels it, as every foreground job. */
    private fun runInApp(run: PhotoBackupRun, first: suspend CoroutineScope.() -> BackupRunRequest) {
        if (foregroundJob === waitingJob) foregroundJob?.cancel()
        foregroundJob = scope.launch {
            val job = coroutineContext.job
            run.runWaitingOutPauses(first(), BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null))) { waiting ->
                if (waiting) waitingJob = job else if (waitingJob === job) waitingJob = null
            }
        }
    }

    /** The Photos drive key arrived with a sign-in again: a run paused for it goes on. Main thread, as the others. */
    fun onDriveKeyArrived() {
        val settings = settingsStore.settings.value
        if (!settings.enabled) return
        if (!inForeground) {
            scope.launch { if (run?.hasUnsentWork() == true) triggers?.continueSoon(settings) }
            return
        }
        // A run under way may have checked the key before it came: one more run once that one ends. One still
        // waiting to start checks it when it does.
        val running = runGoingInApp
        if (running == null) return onAppForeground()
        if (!runStarted) return
        afterKeyJob?.cancel()
        afterKeyJob = scope.launch(Dispatchers.Main) {
            running.join()
            if (inForeground) onAppForeground()
        }
    }

    suspend fun freshStatus(): BackupStatus? {
        run?.refreshStatus()
        return status?.value
    }

    fun refreshStatus() {
        val run = run ?: return
        scope.launch { run.refreshStatus() }
    }

    /** A run paused for a permission goes on once it's granted. Any thread: iOS answers on the photo library's queue. */
    fun onPermissionChanged() {
        rerunIfForeground()
        refreshStatus()
    }

    private fun rerunIfForeground() {
        scope.launch(Dispatchers.Main) { if (inForeground) onAppForeground() }
    }

    /** Off screen a foreground run has no time budget at all, so it stops and a background run takes over. */
    fun onAppBackground() {
        inForeground = false
        afterKeyJob?.cancel()
        foregroundJob?.cancel()
        foregroundJob = null
        val run = run ?: return
        val settings = settingsStore.settings.value
        if (!settings.enabled) return
        scope.launch { if (run.hasUnsentWork()) triggers?.continueSoon(settings) }
    }

    suspend fun runFromBackground(request: BackupRunRequest) {
        if (triggers?.rescansAfterBackgroundWake == true) run?.markWokenInBackground()
        // Another phone turning backup off or logging out cancels the identity's one schedule.
        if (settingsStore.settings.value.enabled && request.trigger.restoresPushSchedule) {
            scope.launch { pushSchedule.ensure(adoptSharedInterval()) }
        }
        val outcome = run?.run(request)
        if (outcome == BackupRunOutcome.Paused && request.trigger == BackupTrigger.UserRequested) rerunIfForeground()
    }

    fun backUpNow() {
        val run = run ?: return
        val request = BackupRunRequest(BackupTrigger.UserRequested, BackupBudget(null))
        // iOS holds a continued-processing task for this; a foreground run, gone with the app, waits out a pause instead.
        val inApp: suspend () -> Unit = {
            if (run.run(request) == BackupRunOutcome.Paused) rerunIfForeground()
        }
        val progress = run.status.map { it.progress }.distinctUntilChanged()
        if (triggers?.startUserRequestedRun(settingsStore.settings.value, progress, inApp) != true) runInApp(run) { request }
    }

    /** One call from a push: enqueues on Android, runs in what's left of the wake on iOS. */
    suspend fun onWake(remaining: Duration, isBackupPush: Boolean = true) {
        val triggers = triggers ?: return
        if (!settingsStore.settings.value.enabled || remaining < MIN_WAKE) return
        if (!isBackupPush && (!triggers.usesOtherPushes || run?.takeOtherPushWake(OTHER_PUSH_WAKE_GAP) != true)) return
        triggers.onWake(remaining) { request -> runFromBackground(request) }
    }

    /** Re-arms what a process death can lose. */
    fun onProcessStart() {
        val settings = settingsStore.settings.value
        if (settings.enabled) triggers?.rearm(settings)
    }

    fun batteryGuidance(): BatteryGuidance? = triggers?.batteryGuidance()

    /** The drive can lose files the phone has marked Done, and nothing else asks the server about those again. */
    fun recheckDriveAndBackUp() {
        val run = run ?: return
        scope.launch {
            run.recheckDrive()
            backUpNow()
        }
    }

    suspend fun forgetDrive() {
        foregroundJob?.cancel()
        run?.forget()
    }

    fun retryFailures() {
        val run = run ?: return
        scope.launch {
            run.retryFailures()
            backUpNow()
        }
    }

    /** Writes in call order: undispatched, each takes the store's queue before returning. */
    fun update(reason: String = "settings", transform: (BackupSettings) -> BackupSettings): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val (before, after) = settingsStore.update(transform)
            if (before.enabled != after.enabled) Logger.i(tag = TAG) { "backup turned ${if (after.enabled) "on" else "off"} by $reason" }
            triggers?.rearm(after)
            refreshStatus()
            when {
                before.enabled && !after.enabled -> {
                    pushSchedule.cancel()
                    foregroundJob?.cancel()
                }
                !before.enabled && after.enabled -> {
                    pushSchedule.schedule(adoptSharedInterval())
                    backUpNow()
                }
                after.enabled && (before.albumIds != after.albumIds || before.onlyNewFromMs != after.onlyNewFromMs) -> backUpNow()
                after.enabled && ((before.wifiOnly && !after.wifiOnly) || (!before.videosOnCellular && after.videosOnCellular)) ->
                    rerunIfForeground()
            }
        }

    /** Throws when the server can't be asked: the caller says so rather than showing a stale value as current. */
    suspend fun loadPushInterval() {
        configFile.read()?.pushIntervalMs?.let { adopt(it) }
    }

    /** Off the caller's scope: leaving the page must not abandon a save between the file and the schedule. */
    suspend fun setPushInterval(intervalMs: Long) = scope.async {
        val clamped = intervalMs.coerceAtLeast(BackupSettings.MIN_PUSH_INTERVAL.inWholeMilliseconds)
        configFile.update { it.copy(pushIntervalMs = clamped) }
        adopt(clamped)
        pushSchedule.correctIfScheduled(settingsStore.settings.value)
    }.await()

    private suspend fun adoptSharedInterval(): BackupSettings {
        try {
            loadPushInterval()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "could not read the shared interval; keeping this device's" }
        }
        return settingsStore.settings.value
    }

    private suspend fun adopt(intervalMs: Long) {
        if (settingsStore.settings.value.pushIntervalMs != intervalMs) {
            settingsStore.update { it.copy(pushIntervalMs = intervalMs) }
        }
    }

    suspend fun albums(): List<DeviceAlbum> = run?.albums().orEmpty()

    fun cameraCoversAllAlbums(): Boolean = run?.cameraCoversAllAlbums ?: false

    /** Runs before logout wipes anything: nothing here may outlive the identity. */
    suspend fun onBeforeLogout(hasSession: Boolean = true) {
        afterKeyJob?.cancel()
        foregroundJob?.cancel()
        run?.stop()
        triggers?.rearm(BackupSettings(enabled = false))
        // Without a session the schedule can't be cancelled, so it keeps firing until another phone or login replaces it.
        if (hasSession && settingsStore.settings.value.enabled) pushSchedule.cancelBeforeLogout()
    }

    fun onPostAuthenticated() {
        afterKeyJob?.cancel()
        foregroundJob?.cancel()
        settingsStore.reset()
        results.reset()
        Logger.d(tag = TAG) { "reset for the signed-in identity" }
        val run = run ?: return
        results.start()
        scope.launch {
            run.resetStatus()
            triggers?.rearm(settingsStore.settings.value)
            if (inForeground) onAppForeground()
        }
    }

    private companion object {
        val OTHER_PUSH_WAKE_GAP = 30.minutes

        const val TAG = "PhotoBackupController"
        val MIN_WAKE = 3.seconds
    }
}
