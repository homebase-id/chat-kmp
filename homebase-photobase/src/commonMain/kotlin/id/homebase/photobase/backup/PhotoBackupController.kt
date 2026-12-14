package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.photobase.PhotobaseConfigFile
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
@OptIn(ExperimentalAtomicApi::class)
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
    // Claimed once, by the job reaching its run or by Back up now replacing it first: the two can't both win.
    @Volatile private var firstStart: AtomicInt? = null
    // Every in-app job is its child, so leaving the app or a stop also reaches one Back up now replaced.
    private val inAppRuns = SupervisorJob(scope.coroutineContext[Job])
    // Set when the app first opens: every foreground run, whoever starts it, waits out what is left.
    private var runNotBefore: TimeMark? = null
    @Volatile private var runStarted = false
    // Waits out the run under way, so a change it read too late gets one more run.
    private var rerunJob: Job? = null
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
        val previous = foregroundJob
        if (previous?.isActive == true) return
        val settings = settingsStore.settings.value
        if (!settings.enabled) {
            scope.launch { run.refreshStatus() }
            return
        }
        runStarted = false
        val start = AtomicInt(WAITING)
        val job = scope.launch(inAppRuns, start = CoroutineStart.LAZY) {
            // One still stopping would turn this run away.
            previous?.join()
            runNotBefore?.let { delay(-it.elapsedNow()) }
            if (!start.compareAndSet(WAITING, STARTED)) return@launch
            runStarted = true
            ensurePushSchedule()
            val fullScan = triggers?.rescansAfterBackgroundWake == true && run.takeWokenInBackground()
            heldVideoTakenBack.await()
            run.run(BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null), forceFullScan = fullScan))
            runHeldVideos(run)
        }
        foregroundJob = job
        firstStart = start
        job.start()
    }

    // A photo held for video work is due in a minute, and nothing else in the app would run then.
    private suspend fun runHeldVideos(run: PhotoBackupRun) {
        val self = currentCoroutineContext()[Job]
        while (true) {
            delay(run.videoHoldLeft() ?: break)
            if (foregroundJob !== self) break
            run.run(BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null)))
        }
    }

    private fun CoroutineScope.ensurePushSchedule() = launch { pushSchedule.ensure(adoptSharedInterval()) }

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
            if (inForeground) onAppForeground()
            refreshStatus()
        }
    }

    /** A video under way finishes first where the platform keeps the app running: a cut-off transcode starts over. */
    fun onAppBackground() {
        inForeground = false
        rerunJob?.cancel()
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
        run?.run(request)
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
            run.run(BackupRunRequest(BackupTrigger.UserRequested, BackupBudget(null)))
        }
        val progress = run.status.map { it.progress }.distinctUntilChanged()
        if (triggers?.startUserRequestedRun(settingsStore.settings.value, progress, inApp) == true) return
        // Callers may be past a suspend on the backup scope, after the app was left: the background takes it then.
        scope.launch(Dispatchers.Main) {
            if (!inForeground) return@launch continueInBackground()
            // Asking again would only restart the user's run going.
            if (foregroundJob?.isActive == true && run.status.value.userRunGoing) return@launch
            // Not at its run yet, the first opening's job would wait behind this one and run untracked after it.
            val replacesOneNotStarted = firstStart?.compareAndSet(WAITING, REPLACED) == true
            if (replacesOneNotStarted) foregroundJob?.cancel()
            runStarted = true
            val job = scope.launch(inAppRuns, start = CoroutineStart.LAZY) {
                // What the replaced job would have done before its run.
                val fullScan = replacesOneNotStarted && triggers?.rescansAfterBackgroundWake == true &&
                    run.takeWokenInBackground()
                if (replacesOneNotStarted) ensurePushSchedule()
                heldVideoTakenBack.await()
                run.run(BackupRunRequest(BackupTrigger.UserRequested, BackupBudget(null), forceFullScan = fullScan))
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
        rerunJob?.cancel()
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
                    rerunJob?.cancel()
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
        rerunJob?.cancel()
        letAppGoFromAnyThread()
        inAppRuns.cancelChildren()
        run?.stop()
        triggers?.rearm(BackupSettings(enabled = false))
        // Without a session the schedule can't be cancelled, so it keeps firing until another phone or login replaces it.
        if (hasSession && settingsStore.settings.value.enabled) pushSchedule.cancelBeforeLogout()
    }

    fun onPostAuthenticated() {
        rerunJob?.cancel()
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
            if (inForeground) onAppForeground()
        }
    }

    private companion object {
        const val WAITING = 0
        const val STARTED = 1
        const val REPLACED = 2
        val OTHER_PUSH_WAKE_GAP = 30.minutes

        const val TAG = "PhotoBackupController"
        val MIN_WAKE = 3.seconds
    }
}
