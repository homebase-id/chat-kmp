package id.homebase.photobase.backup

import id.homebase.api.coroutines.CpuWork
import id.homebase.api.video.BackgroundVideoWork
import id.homebase.api.video.VideoWorkYieldedException
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.NetworkException
import id.homebase.api.client.drives.isMissingDriveKey
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.client.isUnauthorized
import id.homebase.api.client.causes
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.sync.database.DeviceBackupAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

private class BackupRunResult(val outcome: BackupRunOutcome, val pause: BackupPauseReason?)

enum class BackupRunOutcome {
    /** Another run is going and this trigger doesn't outrank it. */
    AlreadyRunning,

    /** "Back up now" took over before this run finished. */
    Superseded,
    Paused,
    Finished,
    OutOfTime,
}

/**
 * The one backup run every trigger calls. It never assumes which trigger that was, and missing a
 * trigger only costs latency: all it trusts is the ledger, the checkpoint and the server.
 *
 * Only one runs at a time. A trigger meeting a run that's going:
 * - "Back up now" stops it and runs instead; where the platform takes the user's run over (Android 14+'s
 *   user-initiated job, iOS's continued processing) it is the one left going when the app closes;
 * - opening the app waits for a background or user run, then runs after it;
 * - every other trigger does nothing, since the run going covers it.
 */
class PhotoBackupRun(
    private val settings: () -> BackupSettings,
    private val ledger: BackupLedger,
    private val source: DeviceChangeSource,
    private val hasher: AssetHasher,
    private val dedupe: BackupDedupe,
    private val uploader: BackupUploader,
    private val results: BackupOutboxResults,
    private val probe: BackupDeviceProbe,
    private val auth: BackupAuth,
    private val scheduler: BackupScheduler,
    private val isStorageFull: suspend (interactive: Boolean) -> Boolean,
    private val drive: BackupDrive = BackupDrive.Ready,
    private val workDispatcher: CoroutineDispatcher? = null,
    /** On sign-out and when Photobase is gone: what was learned of the drive no longer holds. */
    private val onReset: () -> Unit = {},
) {
    val signedIn: Boolean get() = drive.signedIn

    private val mutex = Mutex()
    private val videoPrepare = Mutex()
    private val pace = MutableStateFlow(BackupPace.Full)
    private val videosPreparing = MutableStateFlow(0)

    private val _videoPreparingInApp = MutableStateFlow<Uuid?>(null)
    /** The video a foreground run is transcoding and handing off right now. */
    val videoPreparingInApp: StateFlow<Uuid?> = _videoPreparingInApp.asStateFlow()

    /** The last process ended while holding the app for [video], and not by a crash: that attempt isn't counted as one. */
    suspend fun killedWhileHeld(video: Uuid) = videoPrepare.withLock { ledger.prepareUncounted(video) }

    private val _status = MutableStateFlow(BackupStatus())
    val status: StateFlow<BackupStatus> = _status.asStateFlow()

    private var activeJob: Job? = null

    // Guards activeJob's setting and the four fields below, which callers outside the run's lock read and change.
    private val admission = Mutex()
    private var stopping = 0
    private var activeTrigger: BackupTrigger? = null
    private var activeWork: Job? = null
    private var userRequestsWaiting = 0

    /** The OS took the time back: stop now, leaving every row where a later run can pick it up. */
    fun cancelActive() {
        activeJob?.cancel(CancellationException("backup run expired"))
    }

    /** Returns once the run that was going has written its last row, so a wipe after this can't be written over. */
    suspend fun stop() = exclusively { onReset() }

    /** Runs already waiting for the lock give way rather than start, so they can't get in ahead of [block]. */
    private suspend fun <T> exclusively(block: suspend () -> T): T {
        admission.withLock {
            stopping++
            activeJob?.cancel(CancellationException("backup stopped"))
        }
        try {
            return mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) { admission.withLock { stopping-- } }
        }
    }

    /** Keeps the counts live for whoever is watching, including results that land with no run going. At most one refresh a second: a run ticks per row. */
    suspend fun followLedger(): Unit = coroutineScope {
        launch { results.working.collect { work -> _status.update { it.copy(working = work.values.toList()) } } }
        ledger.changes.collect {
            if (_status.subscriptionCount.value > 0) refreshStatus()
            delay(STATUS_REFRESH_GAP)
        }
    }

    suspend fun albums(): List<DeviceAlbum> = source.albums()

    val cameraCoversAllAlbums: Boolean get() = source.cameraCoversAllAlbums

    suspend fun takeOtherPushWake(gap: Duration): Boolean = ledger.takeOtherPushWake(gap)

    suspend fun markWokenInBackground() = ledger.markWokenInBackground()


    suspend fun hasUnsentWork(): Boolean = ledger.counts().unsent > 0

    fun videoHoldLeft(): Duration? = ledger.videoHoldLeft()

    suspend fun isOnMobileData(): Boolean = !probe.isUnmetered()

    suspend fun refreshStatus(): BackupStatus {
        val counts = ledger.counts()
        val failures = ledger.failures(MAX_FAILURES_SHOWN)
        val lastSuccess = ledger.lastSuccessMs()
        val access = probe.libraryAccess()
        val refreshOff = settings().enabled && probe.isBackgroundRefreshOff()
        val (heldVideos, retryAtMs) = if (counts.pending > 0 && counts.inOutbox == 0L) whyNothingStarts() else null to null
        return _status.updateAndGet {
            it.copy(
                pendingCount = counts.pending + counts.inOutbox,
                queuedCount = (ledger.sendingCount() - counts.uploading).coerceAtLeast(0),
                uploadingCount = counts.uploading,
                backedUpCount = counts.done,
                backedUpBytes = counts.doneBytes,
                remainingBytes = counts.remainingBytes,
                failedCount = counts.failed,
                failures = failures,
                lastSuccessMs = lastSuccess,
                countsRead = true,
                libraryAccess = access,
                canAskForLibrary = access != LibraryAccess.Full && probe.canAskForLibrary(),
                photoLocationsWithheld = access != LibraryAccess.None && probe.photoLocationsWithheld(),
                backgroundRefreshOff = refreshOff,
                heldVideos = heldVideos,
                retryAtMs = retryAtMs,
            )
        }
    }

    /** Why a background run would start on nothing: it takes none of the videos left, or all it takes wait to be tried again. */
    private suspend fun whyNothingStarts(): Pair<HeldVideos?, Long?> {
        val current = settings()
        val state = probe.state()
        val backgroundLimit = backgroundVideoBytes(current, state).takeUnless { current.wifiOnly && !state.isUnmetered }
        return when {
            ledger.hasPendingWithin(backgroundLimit) -> null to ledger.retryAt(backgroundLimit)
            backgroundLimit != null -> HeldVideos.AppOpen to null
            else -> HeldVideos.Wifi to null
        }
    }

    suspend fun resetStatus() {
        _status.value = BackupStatus()
        refreshStatus()
    }

    /** Under the run's lock, so a run that was going can't write a row back after the wipe. */
    suspend fun forget() {
        exclusively {
            ledger.clear()
            onReset()
        }
        resetStatus()
    }

    suspend fun retryFailures() {
        ledger.requeueFailed(alsoCrashed = true)
        refreshStatus()
    }

    /** The run that answers it lists the album choice, and only Done photos in it go back through the server check. */
    suspend fun recheckDrive() {
        ledger.requestDeletionCheck()
        refreshStatus()
    }

    suspend fun run(request: BackupRunRequest): BackupRunOutcome = runReporting(request).outcome

    /** The pause it stopped at, if one that ends without the user: [awaitDevicePauseEnded] waits it out. */
    suspend fun runToAPauseThatEnds(request: BackupRunRequest): BackupPauseReason? =
        runReporting(request).pause?.takeIf { it in PAUSES_THAT_END_BY_THEMSELVES }

    // The pause is read before the lock is let go: after it, another run may have written its own.
    private suspend fun runReporting(request: BackupRunRequest): BackupRunResult {
        if (!admit(request.trigger)) {
            Logger.d(tag = TAG) { "${request.trigger}: a run is already going" }
            return BackupRunResult(BackupRunOutcome.AlreadyRunning, null)
        }
        val job = currentCoroutineContext()[Job]
        // Holding the run's lock now: a cancel here must not leave it held.
        val givesWay = withContext(NonCancellable) { admission.withLock { (stopping > 0).also { if (!it) activeJob = job } } }
        if (givesWay) {
            mutex.unlock()
            Logger.d(tag = TAG) { "${request.trigger}: backup is stopping" }
            return BackupRunResult(BackupRunOutcome.AlreadyRunning, null)
        }
        _status.update { it.copy(isRunning = true, userRunGoing = request.trigger == BackupTrigger.UserRequested) }
        val timings = BackupTimings()
        val started = TimeSource.Monotonic.markNow()
        return try {
            val downloads = if (request.mayDownloadFromCloud) timings else timings + NoCloudDownloads
            val context = workDispatcher?.let { downloads + it + CpuWork(it) } ?: downloads
            val outcome = try {
                coroutineScope {
                    val progress = launch { logProgress(timings) }
                    try {
                        val work = async(context) { followingTheDevice { runLocked(request) } }
                        admission.withLock {
                            activeTrigger = request.trigger
                            activeWork = work
                            // A "Back up now" that arrived while this one waited for the lock.
                            if (userRequestsWaiting > 0) work.cancel(Superseded())
                        }
                        work.await()
                    } finally {
                        progress.cancel()
                    }
                }
            } catch (e: Superseded) {
                currentCoroutineContext().ensureActive()
                Logger.i(tag = TAG) { "${request.trigger}: \"Back up now\" took over" }
                BackupRunOutcome.Superseded
            }
            if (outcome != BackupRunOutcome.Superseded) noteForStuckAlert(request, outcome)
            BackupRunResult(outcome, _status.value.pauseReason.takeIf { outcome == BackupRunOutcome.Paused })
        } finally {
            withContext(NonCancellable) {
                admission.withLock {
                    activeTrigger = null
                    activeWork = null
                }
            }
            hasher.forgetAll()
            Logger.i(tag = TAG) { "timing trigger=${request.trigger} total=${started.elapsedNow().inWholeMilliseconds}ms ${timings.summary()}" }
            activeJob = null
            _status.update { it.copy(isRunning = false, userRunGoing = false) }
            mutex.unlock()
        }
    }

    private suspend fun logProgress(timings: BackupTimings) {
        var prepared = 0L
        var done = ledger.counts().done
        while (true) {
            delay(PROGRESS_LOG_GAP)
            val preparedNow = timings.count(BackupStage.Prepare)
            val doneNow = ledger.counts().done
            val charging = probe.state().isCharging
            Logger.i(tag = TAG) { "progress sending=${ledger.sendingCount()} prepared=+${preparedNow - prepared} done=+${doneNow - done} charging=$charging" }
            prepared = preparedNow
            done = doneNow
        }
    }

    /** True once this trigger holds the lock; false when it gives way to the run that's going. */
    private suspend fun admit(trigger: BackupTrigger): Boolean {
        if (mutex.tryLock()) return true
        val userRequested = trigger == BackupTrigger.UserRequested
        val waits = admission.withLock {
            when {
                userRequested -> {
                    userRequestsWaiting++
                    activeWork?.cancel(Superseded())
                    true
                }
                trigger == BackupTrigger.Foreground -> activeTrigger != BackupTrigger.Foreground
                else -> false
            }
        }
        if (!waits) return false
        try {
            mutex.lock()
        } finally {
            if (userRequested) withContext(NonCancellable) { admission.withLock { userRequestsWaiting-- } }
        }
        return true
    }

    private class Superseded : CancellationException("\"Back up now\" took over")

    private suspend fun noteForStuckAlert(request: BackupRunRequest, outcome: BackupRunOutcome) {
        if (outcome != BackupRunOutcome.Paused) {
            ledger.markRan()
            scheduler.onBackupRan(workLeft = ledger.counts().workLeft)
            return
        }
        val reason = _status.value.pauseReason
        if (request.isInteractive || reason == BackupPauseReason.BackupOff || reason == BackupPauseReason.SignedOut) return
        if (ledger.counts().pending > 0 && ledger.takeStuckAlert()) scheduler.alertBackupStuck()
    }

    /**
     * The network settings, free space and heat hold for the whole run, not just its start, and set its [pace]. Turning backup off, losing
     * Wi-Fi under Wi-Fi only, running low on space or getting too hot pauses it. Losing what videos need starts it over, which
     * leaves videos out and carries on with photos. A send already under way isn't recalled.
     */
    private suspend fun followingTheDevice(run: suspend () -> BackupRunOutcome): BackupRunOutcome {
        while (true) {
            runUntilDeviceChange(run)?.let { return it }
        }
    }

    /** Once [pause] has been gone for [CLEAR_CHECKS] checks in a row, so the edge of Wi-Fi doesn't start a run each flip. */
    suspend fun awaitDevicePauseEnded(pause: BackupPauseReason) {
        Logger.i(tag = TAG) { "waiting in the app for $pause to end" }
        var clearChecks = 0
        while (clearChecks < CLEAR_CHECKS) {
            delay(DEVICE_RECHECK)
            clearChecks = if (devicePause(settings(), probe.state()) == pause) 0 else clearChecks + 1
        }
        Logger.i(tag = TAG) { "$pause ended" }
    }

    private fun devicePause(settings: BackupSettings, state: DeviceState) = backupPauseReason(settings, state, interactive = true)

    /** Null: run it again. */
    private suspend fun runUntilDeviceChange(run: suspend () -> BackupRunOutcome): BackupRunOutcome? = coroutineScope {
        val running = async { run() }
        val change = async { watchDevice() }
        select {
            running.onAwait { outcome ->
                change.cancel()
                outcome
            }
            change.onAwait { reason ->
                running.cancelAndJoin()
                reason?.let {
                    scheduler.rearm(settings())
                    paused(it)
                }
            }
        }
    }

    /** The reason to pause, or null when only what videos need was lost. */
    private suspend fun watchDevice(): BackupPauseReason? {
        val videosWereAllowed = networkAllowsVideos(settings(), probe.state())
        while (true) {
            delay(DEVICE_RECHECK)
            val current = settings()
            val state = probe.state()
            setPace(backupPace(current, state))
            if (!current.enabled) return BackupPauseReason.BackupOff
            if (current.includeLocations && probe.photoLocationsWithheld()) return BackupPauseReason.LocationsWithheld
            val reason = devicePause(current, state)
            if (reason in PAUSES_MID_RUN) return reason
            if (videosWereAllowed && !networkAllowsVideos(current, state)) return null
        }
    }

    private suspend fun runLocked(request: BackupRunRequest): BackupRunOutcome = coroutineScope {
        val interactive = request.isInteractive
        Logger.i(tag = TAG) { "start trigger=${request.trigger} budget=${request.budget.remaining}" }

        // Finding and hashing photos are local, so a slow login restore mustn't hold them up.
        val signedIn = async { timed(BackupStage.Login) { auth.awaitSignedIn() } }
        val current = settings()
        val deviceState = probe.state()
        setPace(backupPace(current, deviceState))
        val localPause = when {
            !current.enabled -> BackupPauseReason.BackupOff
            probe.libraryAccess() == LibraryAccess.None -> BackupPauseReason.NoLibraryAccess
            // Sent now, a photo's location would be missing from its backup for good.
            current.includeLocations && probe.photoLocationsWithheld() -> BackupPauseReason.LocationsWithheld
            else -> backupPauseReason(current, deviceState, interactive)
                ?: BackupPauseReason.StorageFull.takeIf { isStorageFull(false) }
        }
        // Without a ready drive (its key) every photo would be exported, hashed and encrypted only to fail.
        val pause = localPause ?: drive.notReady
        if (pause != null) {
            if (!signedIn.await()) return@coroutineScope paused(BackupPauseReason.SignedOut)
            scheduler.rearm(settings())
            return@coroutineScope paused(pause)
        }

        // Limited access can grow without the change counters saying so, and a new album scope brings in old assets.
        // Cleared only once listed: a run cut before then leaves the rescan for the next.
        val owedRescan = request.rescanIfWoken && ledger.wokenInBackground()
        val fullScan = request.forceFullScan || owedRescan || probe.libraryAccess() == LibraryAccess.Limited
        timed(BackupStage.Scan) {
            // Read once, before listing: a press during the listing stays for the next run.
            val pendingRequest = ledger.deletionCheckRequest()
            val findDeletions = interactive && (pendingRequest != null || ledger.deletionCheckDue())
            val changes = source.changes(ledger.deviceCheckpoint(current.albumIds, fullScan), current.albumIds, findDeletions || fullScan)
            ledger.apply(changes, current.onlyNewFromMs)
            ledger.saveDeviceCheckpoint(changes.newCheckpoint, current.albumIds)
            if (owedRescan) ledger.clearWokenInBackground()
            // A pass that lists the whole device anyway counts as the day's check.
            val listing = changes.listing
            if (listing?.onDevice != null) {
                if (pendingRequest != null) ledger.recheckDone(listing.inChoice)
                ledger.markDeletionsChecked(answered = pendingRequest)
            }
        }
        if (interactive) ledger.requeueFailed()
        if (request.mayDownloadFromCloud) ledger.clearNotOnDeviceDeferrals()
        ledger.requeueMissingKey()
        val before = ledger.counts()

        // A background run is often stopped within minutes, and a stopped transcode starts over: one video, and only first.
        val photosDue = !interactive && ledger.hasPhotosDue()
        val maxVideoBytes = largestVideoBytes(current, deviceState, interactive)?.takeUnless { photosDue }
        val oneVideo = if (interactive) null else OneVideo()
        val initialBackupDone = ledger.isInitialBackupDone()
        val newestFirst = current.newestFirst || initialBackupDone
        val dedupeIdleAt = MutableStateFlow(-1L)
        val hashing = launch {
            withTimeoutOrNull(request.budget.remaining) { hashStage(request, maxVideoBytes, oneVideo, newestFirst, dedupeIdleAt) }
        }

        if (!signedIn.await()) {
            hashing.cancelAndJoin()
            return@coroutineScope paused(BackupPauseReason.SignedOut)
        }
        // What was saved can be out of date; asked only when there is something to send.
        if (before.unsent > 0) {
            // A failing network can hold this read for minutes: a short wake is better spent preparing photos.
            withTimeoutOrNull(minOf(request.budget.remaining, DRIVE_CHECK_LIMIT)) { drive.notReadyNow() }?.let { return@coroutineScope notReady(hashing, it) }
        }
        scheduler.rearm(settings())
        if (isStorageFull(interactive)) {
            hashing.cancelAndJoin()
            return@coroutineScope paused(BackupPauseReason.StorageFull)
        }
        _status.update { it.copy(pauseReason = null) }

        results.start()
        reconcileHandedOff()
        refreshStatus()

        val finished = try {
            withTimeoutOrNull(request.budget.remaining) {
                pipeline(request, maxVideoBytes, oneVideo, newestFirst, hashing, dedupeIdleAt)
                true
            } ?: false
        } catch (e: DriveKeyLost) {
            return@coroutineScope notReady(hashing, BackupPauseReason.NeedsSignIn)
        }
        uploader.kick()
        val settled = timed(BackupStage.Settle) { awaitUploadsSettled(request) }

        val counts = ledger.counts()
        if (finished && settled && counts.pending == 0L && counts.inOutbox + counts.uploading == 0L) {
            ledger.markSucceeded()
            if (!initialBackupDone) ledger.markInitialBackupDone()
        }
        scheduler.rearm(settings())
        // A write that failed on a full phone can be the run's last work, ending it before the watcher looks.
        backupPauseReason(settings(), probe.state(), interactive = true)?.takeIf { it in DEVICE_PAUSES }?.let {
            return@coroutineScope paused(it)
        }
        refreshStatus()
        val outcome = if (request.budget.isExpired) BackupRunOutcome.OutOfTime else BackupRunOutcome.Finished
        Logger.i(tag = TAG) { "end trigger=${request.trigger} outcome=$outcome counts=$counts" }
        // A run that moved nothing would only loop; it waits for the usual triggers.
        val madeProgress = counts.done > before.done || counts.pending < before.pending
        val videosLeft = largestVideoBytes(current, deviceState, interactive) != null && (photosDue || oneVideo?.leftOne == true)
        if ((outcome == BackupRunOutcome.OutOfTime || videosLeft) && counts.unsent > 0 && madeProgress) {
            Logger.i(tag = TAG) { "continuing: ${counts.unsent} left" }
            scheduler.continueSoon(settings())
        } else if (request.trigger != BackupTrigger.Foreground) {
            // Nothing else runs when a hold for video work ends; in the app, the controller runs again itself.
            ledger.videoHoldLeft()?.let { left ->
                Logger.i(tag = TAG) { "continuing when a photo held for video work is due, in $left" }
                scheduler.continueSoon(settings(), after = left)
            }
        }
        outcome
    }

    private suspend fun notReady(hashing: Job, reason: BackupPauseReason): BackupRunOutcome {
        hashing.cancelAndJoin()
        scheduler.rearm(settings())
        return paused(reason)
    }

    private suspend fun paused(reason: BackupPauseReason): BackupRunOutcome {
        Logger.i(tag = TAG) { "paused: $reason" }
        _status.update { it.copy(pauseReason = reason) }
        refreshStatus()
        return BackupRunOutcome.Paused
    }

    /** After a kill the ledger can say QUEUED for a row whose send already finished. Dedupe settles those. */
    private suspend fun reconcileHandedOff() {
        val handedOff = ledger.rowsInOutbox().mapNotNull { row -> row.uniqueId?.let { row to Uuid.parse(it) } }.toMap()
        val sending = uploader.stillSending(handedOff)
        for (uniqueId in handedOff.values - sending) ledger.onOutboxDropped(uniqueId, "no send under way", countsAttempt = false)
    }

    private suspend fun pipeline(
        request: BackupRunRequest,
        maxVideoBytes: Long?,
        oneVideo: OneVideo?,
        newestFirst: Boolean,
        hashing: Job,
        dedupeIdleAt: MutableStateFlow<Long>,
    ) = coroutineScope {
        val toPrepare = Channel<Pair<DeviceBackupAsset, Uuid>>()
        // A video's transcode doesn't take a photo's turn: photos would wait minutes behind it.
        val paced = PacedChannel(toPrepare, pace, videosPreparing) { it.prepare }
        launch {
            try {
                dedupeStage(request, maxVideoBytes, oneVideo, newestFirst, hashing, toPrepare, dedupeIdleAt)
            } finally {
                toPrepare.close()
                // Hashing one ahead would wait for a server check that has stopped.
                if (request.hashesOneAhead) hashing.cancel()
            }
        }
        val room = UploadRoom()
        repeat(BackupPace.Full.prepare) { worker ->
            // On the worker, not withContext around the hand-off: that would throw away a result if cancelled on the way out.
            launch(BackgroundVideoWork) {
                while (true) {
                    val (row, uniqueId) = paced.receive(worker) ?: break
                    val isVideo = BackupMediaType.ofCode(row.mediaType) == BackupMediaType.Video
                    val taken = !request.budget.isExpired && timed(BackupStage.WaitForRoom) { awaitUploadRoom(isVideo, request, room) }
                    try {
                        if (!taken || isStorageFull(false)) {
                            toPrepare.cancel()
                            if (request.hashesOneAhead) hashing.cancel()
                            return@launch
                        }
                        prepare(row, uniqueId, inApp = request.trigger == BackupTrigger.Foreground)
                    } finally {
                        if (taken) room.release(isVideo)
                    }
                }
            }
        }
        hashing.join()
    }

    private suspend fun hashStage(
        request: BackupRunRequest,
        maxVideoBytes: Long?,
        oneVideo: OneVideo?,
        newestFirst: Boolean,
        dedupeIdleAt: StateFlow<Long>,
    ) {
        val claimed = mutableSetOf<String>()
        var waitForExportRoom = true
        coroutineScope {
            val slots = if (request.hashesOneAhead) null else Channel<DeviceBackupAsset>().also { slots ->
                val paced = PacedChannel(slots, pace) { it.hash }
                repeat(BackupPace.Full.hash) { worker ->
                    launch {
                        while (true) hash(paced.receive(worker) ?: break)
                    }
                }
            }
            while (!request.budget.isExpired) {
                val batch = ledger.dueExcept(BackupState.New, maxVideoBytes, HASH_BATCH, newestFirst, claimed)
                if (batch.isEmpty()) break
                for (row in batch) {
                    claimed += row.deviceAssetId
                    if (oneVideo?.takes(row) == false) continue
                    if (waitForExportRoom && row.mediaType != BackupMediaType.Video.code) {
                        waitForExportRoom = hasher.awaitExportRoom(NO_PROGRESS_LIMIT)
                    }
                    if (slots == null) {
                        hash(row)
                        val hashedAt = ledger.changes.value
                        // Caught up since the hash landed: this photo is being prepared or needs no upload.
                        dedupeIdleAt.first { it >= hashedAt }
                    } else {
                        slots.send(row)
                    }
                }
            }
            slots?.close()
        }
    }

    private suspend fun hash(row: DeviceBackupAsset) {
        guarded(row, server = false) {
            val hashed = hasher.hash(row.deviceAssetId, BackupMediaType.ofCode(row.mediaType))
            row.contentHash?.let { previous ->
                Logger.i(tag = TAG) { "rehashed ${row.deviceAssetId} modifiedAt=${row.modifiedAt} unchanged=${previous == hashed.contentHash}" }
            }
            ledger.markHashed(row.deviceAssetId, hashed.contentHash, hashed.uniqueId, hashed.sizeBytes)
        }
    }

    private suspend fun dedupeStage(
        request: BackupRunRequest,
        maxVideoBytes: Long?,
        oneVideo: OneVideo?,
        newestFirst: Boolean,
        hashing: Job,
        toPrepare: Channel<Pair<DeviceBackupAsset, Uuid>>,
        dedupeIdleAt: MutableStateFlow<Long>,
    ) {
        val checked = mutableSetOf<String>()
        while (!request.budget.isExpired) {
            // Read before the query: a hash landing just after it must not look like the last word.
            val hashingDone = hashing.isCompleted
            val seen = ledger.changes.value
            val due = ledger.dueExcept(BackupState.Hashed, maxVideoBytes, DEDUPE_BATCH, newestFirst, checked)
            if (due.isEmpty()) {
                if (hashingDone) return
                dedupeIdleAt.value = seen
                coroutineScope {
                    val waiter = launch { ledger.changes.first { it != seen } }
                    select { waiter.onJoin {}; hashing.onJoin {} }
                    waiter.cancel()
                }
                continue
            }
            checked += due.map { it.deviceAssetId }
            val batch = due.filter { oneVideo?.takes(it) != false }
            if (batch.isEmpty()) continue
            val ids = batch.associateWith { Uuid.parse(it.uniqueId!!) }
            val existing = try {
                timed(BackupStage.ServerCheck) { dedupe.existing(ids.values.toList()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (signInLost(e)) throw DriveKeyLost()
                // Not knowing means not uploading: a failed check can't prove the photo isn't there.
                Logger.w(tag = TAG, throwable = e) { "dedupe check failed" }
                val reason = e.message ?: "dedupe check failed"
                if (e.isOutage()) {
                    ledger.deferForOutage(batch, reason)
                    return
                }
                batch.forEach { ledger.recordFailure(it, reason) }
                continue
            }
            for ((row, uniqueId) in ids) {
                when (uniqueId) {
                    in existing.has -> ledger.markDone(row.deviceAssetId)
                    // Not backed up, and not to be: "check the drive again" passes over it.
                    in existing.deletedForGood -> ledger.markSkipped(row.deviceAssetId, DELETED_FOR_GOOD)
                    else -> {
                        toPrepare.send(row to uniqueId)
                        continue
                    }
                }
                hasher.forget(row.deviceAssetId)
            }
        }
    }

    private suspend fun prepare(row: DeviceBackupAsset, uniqueId: Uuid, inApp: Boolean) {
        val isVideo = BackupMediaType.ofCode(row.mediaType) == BackupMediaType.Video
        results.onPreparing(uniqueId, isVideo)
        try {
            guarded(row) {
                if (isVideo) {
                    videosPreparing.update { it + 1 }
                    try {
                        crashGuarded(row, uniqueId) {
                            if (inApp) _videoPreparingInApp.value = uniqueId
                            try {
                                handOff(row, uniqueId, Unguarded)
                            } finally {
                                _videoPreparingInApp.value = null
                            }
                        } ?: ledger.markCrashedPreparing(row.deviceAssetId)
                    } finally {
                        videosPreparing.update { it - 1 }
                    }
                } else {
                    var clipHeld = false
                    // A clip makes way for a video, not for another clip: that one is short, and the photo would wait a minute.
                    fun giveWayToAVideo() {
                        if (videosPreparing.value > 0) throw VideoWorkYieldedException()
                    }
                    // A Live Photo's clip is known before its export; a motion photo's only once its file is read.
                    if (BackupMediaType.ofCode(row.mediaType) == BackupMediaType.LivePhoto) giveWayToAVideo()
                    handOff(row, uniqueId, object : TranscodeGuard {
                        override fun giveWayIfBusy() = giveWayToAVideo()

                        override suspend fun invoke(transcode: suspend () -> HandOffResult): HandOffResult? {
                            giveWayIfBusy()
                            return crashGuarded(row, uniqueId, isClip = true, transcode).also { clipHeld = it == null }
                        }
                    })
                    // Queued without its clip: a later resend tries the clip again.
                    if (clipHeld) ledger.prepareEnded(uniqueId)
                }
            }
        } finally {
            results.onPrepareEnded(uniqueId)
        }
    }

    // One at a time, so a process death points at the transcode that ran and no other. Null once earlier tries never ended.
    private suspend fun <T : Any> crashGuarded(row: DeviceBackupAsset, uniqueId: Uuid, isClip: Boolean = false, block: suspend () -> T): T? {
        if (isClip) lockForClip() else videoPrepare.lock()
        try {
            return coroutineScope {
                val unfinished = ledger.unfinishedPrepares(uniqueId)
                if (unfinished >= MAX_UNFINISHED_PREPARES) {
                    Logger.w(tag = TAG) { "asset ${row.deviceAssetId}: $unfinished prepares never ended" }
                    return@coroutineScope null
                }
                ledger.prepareStarting(uniqueId)
                // Ended on cancel, not on return: a cancelled ffmpeg can take 30 s to stop, and the app being killed then is no crash.
                val ended = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            try {
                                ledger.prepareEnded(uniqueId)
                            } catch (e: Exception) {
                                Logger.w(tag = TAG, throwable = e) { "couldn't clear the prepare count of ${row.deviceAssetId}" }
                            }
                        }
                    }
                }
                try {
                    block()
                } finally {
                    ended.cancel()
                }
            }
        } finally {
            videoPrepare.unlock()
        }
    }

    // A clip waits behind another clip, not behind one that hangs: the other prepare worker would be stuck with it.
    private suspend fun lockForClip() {
        var locked = false
        withTimeoutOrNull(CLIP_WAIT) {
            videoPrepare.lock()
            locked = true
        }
        if (!locked) throw VideoWorkYieldedException()
    }

    private suspend fun handOff(row: DeviceBackupAsset, uniqueId: Uuid, transcoding: TranscodeGuard) {
        val handedOff = timed(BackupStage.Prepare) { uploader.handOff(row, uniqueId, transcoding) }
        // Leaving the app cancels the run. A row left unmarked is sent again, over a body file the session is still reading.
        withContext(NonCancellable) {
            when (handedOff) {
                HandOffResult.Queued -> {
                    // Tracked first: a verdict landing between the two calls must find it to settle.
                    results.onHandedOff(uniqueId)
                    if (ledger.markQueued(row.deviceAssetId)) results.onSettledBeforeHandOff(uniqueId)
                }
                is HandOffResult.Sending -> ledger.markSending(uniqueId, handedOff.taskId)
                HandOffResult.ChangedUnderUs -> ledger.markChangedUnderUs(row.deviceAssetId)
            }
        }
        if (handedOff == HandOffResult.Queued) uploader.kick()
    }

    // Gone, swapped mid-read, or refused by the server: every photo left would fail the same way.
    private suspend fun signInLost(e: Exception): Boolean {
        if (!drive.signedIn || e.causes().any { it is AppNotSignedIn }) return true
        if (!e.isUnauthorized()) return false
        return try {
            drive.signOutIfRefused()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // Couldn't ask: the photo's own failure stands.
            false
        }
    }

    private suspend inline fun guarded(row: DeviceBackupAsset, server: Boolean = true, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AssetPermanentlyUnavailableException) {
            ledger.markSkipped(row.deviceAssetId, e.reason)
        } catch (e: AssetNotOnDeviceException) {
            ledger.deferUntilOnDevice(row)
        } catch (e: StorageOutException) {
            ledger.deferUntilStorageBack(row)
        } catch (e: VideoWorkYieldedException) {
            ledger.deferForOtherVideoWork(row)
        } catch (e: Exception) {
            // Every other photo would fail the same way: the run stops, and the photo isn't charged.
            if (e.isMissingDriveKey() || (server && signInLost(e))) throw DriveKeyLost()
            Logger.w(tag = TAG, throwable = e) { "asset ${row.deviceAssetId} failed in state ${row.state}" }
            val reason = e.message ?: e::class.simpleName.orEmpty()
            // The drive key is read from the server before a photo is locked: its failure says nothing about the photo.
            if (e is NetworkException || (e is ZkKeyStore.DriveKeysNotRead && (e.cause as? Exception)?.isOutage() == true)) ledger.deferForOutage(listOf(row), reason)
            // A full phone fails the write, not the photo; the watcher pauses the run.
            else if (!probe.state().isPhoneStorageLow) ledger.recordFailure(row, reason)
        }
    }

    /**
     * Small batches, so a whole library is never encrypted up front. True takes a place in [room], to be released when
     * the caller is done with the row; false: nothing is moving, so stop until a later run.
     */
    private suspend fun awaitUploadRoom(isVideo: Boolean, request: BackupRunRequest, room: UploadRoom): Boolean {
        while (true) {
            val seen = activity(room)
            val othersHold = room.take(isVideo) { preparing ->
                // Videos stay on the Outbox whatever the uploader's own limit.
                val outboxHasRoom = !isVideo || results.unsettled.value.size + preparing < MAX_OUTBOX_HANDED_OFF
                // Rows the Outbox is backing off don't hold up the rest; twice the limit stops an outage staging the library.
                val hasRoom = ledger.sendingCount() + preparing < uploader.maxHandedOff &&
                    ledger.handedOffCount() + preparing < uploader.maxHandedOff * 2
                hasRoom && outboxHasRoom
            } ?: return true
            if (othersHold > 0) {
                // Comes back when the other worker is done with its row, after a video's transcode of minutes perhaps.
                if (!awaitActivity(seen, room, limit = request.budget.remaining, onProgress = false)) return false
                continue
            }
            val waitingIsUseful = if (uploader.outlivesProcess) request.isInteractive else results.unsettled.value.isNotEmpty()
            if (!waitingIsUseful || !awaitActivity(seen, room)) return false
        }
    }

    private suspend fun awaitUploadsSettled(request: BackupRunRequest): Boolean {
        val budget = request.budget
        if (budget.isExpired) return results.unsettled.value.isEmpty()
        val waitForSends = request.isInteractive && uploader.outlivesProcess
        return withTimeoutOrNull(budget.remaining) {
            while (true) {
                val seen = activity()
                if (results.unsettled.value.isEmpty() && !(waitForSends && ledger.uploadingCount() > 0)) break
                if (!awaitActivity(seen)) return@withTimeoutOrNull false
            }
            true
        } ?: false
    }

    private fun setPace(next: BackupPace) {
        if (pace.value == next) return
        pace.value = next
        Logger.i(tag = TAG) { "pace hash=${next.hash} prepare=${next.prepare}" }
    }

    private data class Activity(val progress: Long, val unsettled: Set<Uuid>, val ledger: Long, val released: Long)

    private fun activity(room: UploadRoom? = null) =
        Activity(results.progress.value, results.unsettled.value, ledger.changes.value, room?.released?.value ?: 0L)

    /** Read [seen] before the check that waits: a change between the two still wakes it. */
    private suspend fun awaitActivity(
        seen: Activity,
        room: UploadRoom? = null,
        limit: Duration = NO_PROGRESS_LIMIT,
        onProgress: Boolean = true,
    ): Boolean = withTimeoutOrNull(limit) {
        combine(results.progress, results.unsettled, ledger.changes, room?.released ?: flowOf(0L)) { progress, unsettled, changes, released ->
            Activity(if (onProgress) progress else seen.progress, unsettled, changes, released)
        }.first { it != seen }
        true
    } ?: false

    companion object {
        private const val TAG = "PhotoBackupRun"
        private const val DELETED_FOR_GOOD = "deleted for good from the bin"
        private const val HASH_BATCH = 16
        private val DRIVE_CHECK_LIMIT = 15.seconds
        private const val MAX_UNFINISHED_PREPARES = 2
        private val CLIP_WAIT: Duration = 1.minutes
        private const val MAX_FAILURES_SHOWN = 20
        private val NO_PROGRESS_LIMIT: Duration = 2.minutes
        private val STATUS_REFRESH_GAP: Duration = 1.seconds
        private val DEVICE_RECHECK: Duration = 5.seconds
        private const val CLEAR_CHECKS = 2
        private val PROGRESS_LOG_GAP: Duration = 30.seconds
        private val DEVICE_PAUSES = setOf(BackupPauseReason.PhoneStorageLow, BackupPauseReason.TooHot)
        private val PAUSES_MID_RUN = DEVICE_PAUSES + BackupPauseReason.WaitingForWifi

        /** Every pause [devicePause] finds, as [backupPauseReason] gives them. */
        private val PAUSES_THAT_END_BY_THEMSELVES = setOf(
            BackupPauseReason.PhoneStorageLow,
            BackupPauseReason.TooHot,
            BackupPauseReason.NoNetwork,
            BackupPauseReason.WaitingForWifi,
        )

        val WORKER_BUDGET: Duration = 9.minutes
    }
}

private class DriveKeyLost : Exception("the Photos drive key or sign-in is missing")

private fun Exception.isOutage(): Boolean = FailureKind.of(this).clearsUpByItself

/**
 * Rows being prepared count against the limit, so the prepare workers together never pass it. Photos and videos count
 * apart: a video's transcode of minutes mustn't hold photos back (on iOS they don't even go to the same place). The
 * price: a photo and a video prepared at once can put one row over.
 */
internal class UploadRoom {
    private val check = Mutex()
    private val photos = MutableStateFlow(0)
    private val videos = MutableStateFlow(0)
    private val _released = MutableStateFlow(0L)
    val released: StateFlow<Long> = _released.asStateFlow()

    /** Null when [fits] took a place; else the places of this kind other workers held when it didn't fit. */
    suspend fun take(isVideo: Boolean, fits: suspend (preparing: Int) -> Boolean): Int? = check.withLock {
        val held = counter(isVideo).value
        if (fits(held)) null.also { counter(isVideo).update { it + 1 } } else held
    }

    fun release(isVideo: Boolean) {
        counter(isVideo).update { it - 1 }
        _released.update { it + 1 }
    }

    private fun counter(isVideo: Boolean) = if (isVideo) videos else photos
}

/** A background run's one video: the first stage to reach a video takes it, and the others wait for a later run. */
@OptIn(ExperimentalAtomicApi::class)
private class OneVideo {
    private val taken = AtomicReference<String?>(null)

    /** Turned one away, so a later run has a video to do. */
    var leftOne = false
        private set

    fun takes(row: DeviceBackupAsset): Boolean {
        if (row.mediaType != BackupMediaType.Video.code) return true
        if (taken.compareAndSet(null, row.deviceAssetId) || taken.load() == row.deviceAssetId) return true
        leftOne = true
        return false
    }
}
