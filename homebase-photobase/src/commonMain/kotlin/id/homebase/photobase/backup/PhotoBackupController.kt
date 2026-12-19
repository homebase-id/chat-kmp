package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.photobase.PhotobaseConfigFile
import kotlin.concurrent.Volatile
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    @Volatile private var foregroundJob: Job? = null
    // Every in-app job is its child, so leaving the app or a stop also reaches one Back up now replaced.
    private val inAppRuns = SupervisorJob(scope.coroutineContext[Job])
    private val inAppScope = CoroutineScope(scope.coroutineContext + inAppRuns)
    // Set when the app first opens: every foreground run, whoever starts it, waits out what is left.
    private var runNotBefore: TimeMark? = null
    @Volatile private var runStarted = false
    // Waits out the run under way, so a change it read too late gets one more run.
    @Volatile private var rerunJob: Job? = null
    // While the app is open, waits for a pause that ends by itself to end, then backs up again.
    @Volatile private var pauseWatch: Job? = null
    // Bumped by logout, Forget drive, backup off and sign-in, so a run that began before one doesn't arm a watch after it.
    @Volatile private var stops = 0
    // Stops the run kept going after the app was left once its video is handed off.
    @Volatile private var videoWatch: Job? = null
    // The watch whose job started: offline it never does, and nothing then keeps the app running.
    @Volatile private var heldWatch: Job? = null
    // Before any run's crash check: a run counting the held video first would take it as crashed.
    private val heldVideoTakenBack = scope.async(start = CoroutineStart.LAZY) { takeBackHeldVideo() }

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
        letAppGo()
        if (runNotBefore == null && runAfter > Duration.ZERO) runNotBefore = timeSource.markNow() + runAfter
        val run = run ?: return
        if (foregroundJob?.isActive == true) return
        val settings = settingsStore.settings.value
        if (!settings.enabled) {
            scope.launch { run.refreshStatus() }
            return
        }
        runStarted = false
        val job = inAppScope.launch(start = CoroutineStart.LAZY) {
            awaitReplacedJobs()
            runNotBefore?.let { delay(-it.elapsedNow()) }
            runStarted = true
            ensurePushSchedule()
            runInApp(run, BackupTrigger.Foreground)
            runHeldVideos(run)
        }
        foregroundJob = job
        job.start()
    }

    private suspend fun runInApp(run: PhotoBackupRun, trigger: BackupTrigger) {
        heldVideoTakenBack.await()
        run.runAndWatchPause(BackupRunRequest(trigger, BackupBudget(null), rescanIfWoken = triggers?.rescansAfterBackgroundWake == true))
    }

    // Jobs this one replaced, the newest only last: one still stopping would turn this run away.
    private suspend fun awaitReplacedJobs() {
        val self = currentCoroutineContext()[Job]
        inAppRuns.children.filter { it !== self }.forEach { it.join() }
    }

    // A photo held for video work is due in a minute, and nothing else in the app would run then.
    private suspend fun runHeldVideos(run: PhotoBackupRun) {
        val self = currentCoroutineContext()[Job]
        while (true) {
            delay(run.videoHoldLeft() ?: break)
            if (foregroundJob !== self) break
            run.runAndWatchPause(BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null)))
        }
    }

    private fun CoroutineScope.ensurePushSchedule() = launch { pushSchedule.ensure(adoptSharedInterval()) }

    /**
     * A run paused for something that ends by itself (Wi-Fi, the network, heat, storage), whoever started it: the
     * open app backs up again once it has. Any thread.
     */
    private suspend fun PhotoBackupRun.runAndWatchPause(request: BackupRunRequest) {
        val stopsBefore = stops
        // This run reports its own pause: one watched from before would start a run nobody needs.
        pauseWatch?.cancel()
        runToAPauseThatEnds(request)?.let { watchPause(this, it, stopsBefore) }
    }

    // A stop after the run began (logout, Forget drive, backup off) may have cancelled pending work before this.
    private fun watchPause(run: PhotoBackupRun, pause: BackupPauseReason, stopsBefore: Int) {
        if (stops != stopsBefore) return
        pauseWatch?.cancel()
        pauseWatch = scope.launch {
            if (!withContext(Dispatchers.Main) { inForeground && settingsStore.settings.value.enabled }) return@launch
            run.awaitDevicePauseEnded(pause)
            withContext(Dispatchers.Main) {
                if (stops == stopsBefore && inForeground && settingsStore.settings.value.enabled) runAgainInApp()
            }
        }
    }

    private fun cancelPendingRuns() {
        rerunJob?.cancel()
        pauseWatch?.cancel()
    }

    /** Leaving the app only cancels: a run that pauses after the app is back may still be waited out. */
    private fun stopPendingRuns() {
        stops++
        cancelPendingRuns()
    }

    /** The Photos drive key arrived with a sign-in again: a run paused for it goes on. Main thread, as the others. */
    fun onDriveKeyArrived() {
        val settings = settingsStore.settings.value
        if (!settings.enabled) return
        if (!inForeground) return continueInBackground()
        runAgainInApp()
    }

    /**
     * A run under way may have read what changed before it did: one more run once that one ends. One still waiting
     * to start reads it when it does. Main thread.
     */
    private fun runAgainInApp() {
        val running = foregroundJob?.takeIf { it.isActive }
        if (running == null) return onAppForeground()
        if (!runStarted) return
        rerunJob?.cancel()
        rerunJob = scope.launch(Dispatchers.Main) {
            running.join()
            if (inForeground) onAppForeground()
        }
    }

    suspend fun freshStatus(): BackupStatus? {
        run?.refreshStatus()
        return status?.value
    }

    /**
     * [onRefreshed] runs exactly once, on the controller's scope: with the status this refresh wrote, or null when
     * there is no run, the refresh failed or the scope was already cancelled.
     */
    @OptIn(DelicateCoroutinesApi::class)
    fun refreshStatus(onRefreshed: (BackupStatus?) -> Unit = {}) {
        val run = run ?: return onRefreshed(null)
        // ATOMIC: the body, and so the finally, runs even when the scope is cancelled before it starts.
        scope.launch(start = CoroutineStart.ATOMIC) {
            var fresh: BackupStatus? = null
            try {
                fresh = run.refreshStatus()
            } finally {
                onRefreshed(fresh)
            }
        }
    }

    /** A run paused for a permission goes on once it's granted. Any thread: iOS answers on the photo library's queue. */
    fun onPermissionChanged() {
        scope.launch(Dispatchers.Main) {
            // A run going read the old access: one more once it ends, since a dialog no longer cuts it.
            if (inForeground) runAgainInApp()
            refreshStatus()
        }
    }

    /** A video under way finishes first where the platform keeps the app running: a cut-off transcode starts over. */
    fun onAppBackground() {
        inForeground = false
        cancelPendingRuns()
        if (!keepRunningForVideo()) stopInAppRun()
    }

    private fun stopInAppRun() {
        inAppRuns.cancelChildren()
        continueInBackground()
    }

    private fun keepRunningForVideo(): Boolean {
        val run = run ?: return false
        val running = foregroundJob?.takeIf { it.isActive } ?: return false
        // Not started yet, it waits for the run before it to stop: the video is that one's, and is cut off anyway.
        if (!runStarted) return false
        val video = run.videoPreparingInApp.value ?: return false
        val kept = try {
            triggers?.keepAppRunningForVideo(settingsStore.settings.value, video) == true
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "couldn't keep the app running for the video" }
            false
        }
        if (!kept) return false
        inAppRuns.children.filter { it !== running }.forEach { it.cancel() }
        Logger.i(tag = TAG) { "left the app mid-transcode: the run goes on until the video is handed off" }
        // Armed now: the job may never start, and the process can die before the video is handed off.
        continueInBackground()
        videoWatch = scope.launch(Dispatchers.Main) {
            run.videoPreparingInApp.first { it != video }
            running.cancelAndJoin()
            videoWatch = null
            triggers?.stopKeepingAppRunning()
            // Background runs turned away while held left the rest to this.
            continueInBackground()
        }
        return true
    }

    private fun letAppGo() {
        val watch = videoWatch ?: return
        watch.cancel()
        videoWatch = null
        triggers?.stopKeepingAppRunning()
    }

    private suspend fun letAppGoFromAnyThread() {
        if (videoWatch != null) withContext(Dispatchers.Main) { letAppGo() }
    }

    /** Stopped by the OS first, the run stops as leaving would have stopped it. */
    suspend fun holdAppForVideo() {
        val watch = withContext(Dispatchers.Main) { videoWatch?.also { heldWatch = it } } ?: return
        try {
            watch.join()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                if (videoWatch === watch && watch.isActive) {
                    watch.cancel()
                    videoWatch = null
                    triggers?.stopKeepingAppRunning()
                    stopInAppRun()
                }
            }
        }
    }

    private fun continueInBackground() {
        val run = run ?: return
        val settings = settingsStore.settings.value
        if (!settings.enabled) return
        scope.launch { if (run.hasUnsentWork()) triggers?.continueSoon(settings) }
    }

    suspend fun runFromBackground(request: BackupRunRequest) {
        val watch = videoWatch
        if (watch != null) {
            if (!request.budget.remaining.isFinite()) watch.join() else if (!stopInAppRunUnlessHeld()) return
        }
        if (triggers?.rescansAfterBackgroundWake == true) run?.markWokenInBackground()
        // Another phone turning backup off or logging out cancels the identity's one schedule.
        if (settingsStore.settings.value.enabled && request.trigger.restoresPushSchedule) {
            scope.ensurePushSchedule()
        }
        heldVideoTakenBack.await()
        run?.runAndWatchPause(request)
    }

    /** False while the hold keeps the app running: its end arms the background again, so a window isn't spent waiting. */
    private suspend fun stopInAppRunUnlessHeld(): Boolean {
        var held = false
        val stopping = withContext(Dispatchers.Main) {
            val watch = videoWatch ?: return@withContext null
            held = watch === heldWatch
            if (held) return@withContext null
            letAppGo()
            inAppRuns.children.toList().onEach { it.cancel() }
        }
        stopping?.forEach { it.join() }
        return !held
    }

    private suspend fun takeBackHeldVideo() {
        try {
            val killed = triggers?.takeVideoHeldWhenKilled()
            triggers?.stopKeepingAppRunning()
            if (killed != null) run?.killedWhileHeld(killed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "couldn't take back the video held when the last process ended" }
        }
    }

    fun backUpNow() {
        val run = run ?: return
        val inApp: suspend () -> Unit = {
            heldVideoTakenBack.await()
            run.runAndWatchPause(BackupRunRequest(BackupTrigger.UserRequested, BackupBudget(null)))
        }
        val progress = run.status.map { it.progress }.distinctUntilChanged()
        if (triggers?.startUserRequestedRun(settingsStore.settings.value, progress, inApp) == true) return
        // Callers may be past a suspend on the backup scope, after the app was left: the background takes it then.
        scope.launch(Dispatchers.Main) {
            if (!inForeground) return@launch continueInBackground()
            // Replaced, whatever it was doing: left alone, a job not yet at its run would run untracked after this one.
            // The user's run would supersede its run anyway.
            foregroundJob?.cancel()
            runStarted = false
            val job = inAppScope.launch(start = CoroutineStart.LAZY) {
                awaitReplacedJobs()
                // Only now: until then any video in progress is the replaced job's, and is being cut off.
                runStarted = true
                // What the replaced job may not have got to.
                ensurePushSchedule()
                runInApp(run, BackupTrigger.UserRequested)
                runHeldVideos(run)
            }
            foregroundJob = job
            job.start()
        }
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
        heldVideoTakenBack.start()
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
        stopPendingRuns()
        letAppGoFromAnyThread()
        inAppRuns.cancelChildren()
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
                    stopPendingRuns()
                    letAppGoFromAnyThread()
                    inAppRuns.cancelChildren()
                }
                !before.enabled && after.enabled -> {
                    pushSchedule.schedule(adoptSharedInterval())
                    backUpNow()
                }
                after.enabled && (
                    before.albumIds != after.albumIds || before.onlyNewFromMs != after.onlyNewFromMs ||
                        (before.includeLocations && !after.includeLocations)
                    ) -> backUpNow()
                // On Wi-Fi a looser rule for mobile data changes nothing.
                after.enabled && after.allowsMoreOnCellularThan(before) && run?.isOnMobileData() == true ->
                    withContext(Dispatchers.Main) { if (inForeground) runAgainInApp() }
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
        // Read on Photos' own sign-in: without one there's nothing to ask, and no anomaly to log.
        if (run?.signedIn == false) return settingsStore.settings.value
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
        stopPendingRuns()
        letAppGoFromAnyThread()
        inAppRuns.cancelChildren()
        run?.stop()
        triggers?.rearm(BackupSettings(enabled = false))
        // Without a session the schedule can't be cancelled, so it keeps firing until another phone or login replaces it.
        if (hasSession && settingsStore.settings.value.enabled) pushSchedule.cancelBeforeLogout()
    }

    fun onPostAuthenticated() {
        stopPendingRuns()
        letAppGo()
        inAppRuns.cancelChildren()
        settingsStore.reset()
        results.reset()
        Logger.d(tag = TAG) { "reset for the signed-in identity" }
        val run = run ?: return
        results.start()
        scope.launch {
            run.resetStatus()
            triggers?.rearm(settingsStore.settings.value)
            withContext(Dispatchers.Main) { if (inForeground) onAppForeground() }
        }
    }

    private companion object {
        val OTHER_PUSH_WAKE_GAP = 30.minutes

        const val TAG = "PhotoBackupController"
        val MIN_WAKE = 3.seconds
    }
}
