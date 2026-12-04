package id.homebase.photobase.backup

import id.homebase.api.video.BackgroundVideoWork
import id.homebase.api.video.VideoWorkYieldedException
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.NetworkException
import id.homebase.api.client.drives.isMissingDriveKey
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.sync.database.DeviceBackupAsset
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.channels.toList
import kotlinx.coroutines.joinAll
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
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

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
 * - "Back up now" stops it and runs instead, so the user's run is the one left going when the app closes;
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
) {
    private val mutex = Mutex()
    private val videoPrepare = Mutex()

    private val _status = MutableStateFlow(BackupStatus())
    val status: StateFlow<BackupStatus> = _status.asStateFlow()

    private var activeJob: Job? = null

    // Runs never overlap, so this serves the run that's going.
    @OptIn(ExperimentalAtomicApi::class)
    private val outageThisPass = AtomicBoolean(false)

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
    suspend fun stop() = exclusively {}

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

    suspend fun takeWokenInBackground(): Boolean = ledger.takeWokenInBackground()

    suspend fun hasUnsentWork(): Boolean = ledger.counts().unsent > 0

    suspend fun refreshStatus() {
        val counts = ledger.counts()
        val failures = ledger.failures(MAX_FAILURES_SHOWN)
        val lastSuccess = ledger.lastSuccessMs()
        val access = probe.libraryAccess()
        val refreshOff = settings().enabled && probe.isBackgroundRefreshOff()
        val heldVideos = if (counts.pending > 0 && counts.inOutbox == 0L) heldVideos() else null
        _status.update {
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
                libraryAccess = access,
                photoLocationsWithheld = access != LibraryAccess.None && probe.photoLocationsWithheld(),
                backgroundRefreshOff = refreshOff,
                heldVideos = heldVideos,
            )
        }
    }

    /** Null when a background run would find something to start on. */
    private suspend fun heldVideos(): HeldVideos? {
        val current = settings()
        val state = probe.state()
        val backgroundLimit = backgroundVideoBytes(current, state).takeUnless { current.wifiOnly && !state.isUnmetered }
        return when {
            ledger.hasPendingWithin(backgroundLimit) -> null
            backgroundLimit != null -> HeldVideos.AppOpen
            else -> HeldVideos.Wifi
        }
    }

    suspend fun resetStatus() {
        _status.value = BackupStatus()
        refreshStatus()
    }

    /** Under the run's lock, so a run that was going can't write a row back after the wipe. */
    suspend fun forget() {
        exclusively { ledger.clear() }
        resetStatus()
    }

    suspend fun retryFailures() {
        ledger.requeueFailed(alsoCrashed = true)
        refreshStatus()
    }

    suspend fun recheckDrive() {
        ledger.recheckDone()
        refreshStatus()
    }

    suspend fun run(request: BackupRunRequest): BackupRunOutcome {
        if (!admit(request.trigger)) {
            Logger.d(tag = TAG) { "${request.trigger}: a run is already going" }
            return BackupRunOutcome.AlreadyRunning
        }
        val job = currentCoroutineContext()[Job]
        // Holding the run's lock now: a cancel here must not leave it held.
        val givesWay = withContext(NonCancellable) { admission.withLock { (stopping > 0).also { if (!it) activeJob = job } } }
        if (givesWay) {
            mutex.unlock()
            Logger.d(tag = TAG) { "${request.trigger}: backup is stopping" }
            return BackupRunOutcome.AlreadyRunning
        }
        _status.update { it.copy(isRunning = true, userRunGoing = request.trigger == BackupTrigger.UserRequested) }
        val timings = BackupTimings()
        val started = TimeSource.Monotonic.markNow()
        return try {
            val context = if (request.mayDownloadFromCloud) timings else timings + NoCloudDownloads
            val outcome = try {
                coroutineScope {
                    val work = async(context) { followingTheNetwork { runLocked(request) } }
                    admission.withLock {
                        activeTrigger = request.trigger
                        activeWork = work
                        // A "Back up now" that arrived while this one waited for the lock.
                        if (userRequestsWaiting > 0) work.cancel(Superseded())
                    }
                    work.await()
                }
            } catch (e: Superseded) {
                currentCoroutineContext().ensureActive()
                Logger.i(tag = TAG) { "${request.trigger}: \"Back up now\" took over" }
                BackupRunOutcome.Superseded
            }
            if (outcome != BackupRunOutcome.Superseded) noteForStuckAlert(request, outcome)
            outcome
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
     * The network settings, free space and heat hold for the whole run, not just its start. Turning backup off, losing
     * Wi-Fi under Wi-Fi only, running low on space or getting too hot pauses it. Losing what videos need starts it over, which
     * leaves videos out and carries on with photos. A send already under way isn't recalled.
     */
    private suspend fun followingTheNetwork(run: suspend () -> BackupRunOutcome): BackupRunOutcome {
        while (true) {
            runUntilNetworkChange(run)?.let { return it }
        }
    }

    /** Null: run it again. */
    private suspend fun runUntilNetworkChange(run: suspend () -> BackupRunOutcome): BackupRunOutcome? = coroutineScope {
        val running = async { run() }
        val change = async { awaitNetworkChange() }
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
    private suspend fun awaitNetworkChange(): BackupPauseReason? {
        val videosWereAllowed = networkAllowsVideos(settings(), probe.state())
        while (true) {
            delay(NETWORK_RECHECK)
            val current = settings()
            val state = probe.state()
            if (!current.enabled) return BackupPauseReason.BackupOff
            val reason = backupPauseReason(current, state, interactive = true)
            if (reason in PAUSES_MID_RUN) return reason
            if (videosWereAllowed && !networkAllowsVideos(current, state)) return null
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun runLocked(request: BackupRunRequest): BackupRunOutcome = coroutineScope {
        val interactive = request.isInteractive
        Logger.i(tag = TAG) { "start trigger=${request.trigger} budget=${request.budget.remaining}" }
        outageThisPass.store(false)

        // Finding and hashing photos are local, so a slow login restore mustn't hold them up in a short wake.
        val signedIn = async { timed(BackupStage.Login) { auth.awaitSignedIn() } }
        val current = settings()
        val deviceState = probe.state()
        val localPause = when {
            !current.enabled -> BackupPauseReason.BackupOff
            probe.libraryAccess() == LibraryAccess.None -> BackupPauseReason.NoLibraryAccess
            else -> backupPauseReason(current, deviceState, interactive)
                ?: BackupPauseReason.StorageFull.takeIf { isStorageFull(false) }
        }
        // Without a ready drive (its key) every photo would be exported, hashed and encrypted only to fail.
        val pause = localPause ?: drive.notReady
        if (pause != null) {
            if (!signedIn.await()) return@coroutineScope paused(BackupPauseReason.SignedOut)
            scheduler.rearm(current)
            return@coroutineScope paused(pause)
        }

        // Limited access can grow without the change counters saying so, and a new album scope brings in old assets.
        val fullScan = request.forceFullScan || probe.libraryAccess() == LibraryAccess.Limited
        timed(BackupStage.Scan) {
            val changes = source.changes(ledger.deviceCheckpoint(current.albumIds, fullScan), current.albumIds, request.findDeletions || fullScan)
            ledger.apply(changes, current.onlyNewFromMs)
            ledger.saveDeviceCheckpoint(changes.newCheckpoint, current.albumIds)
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
        val hashing = launch {
            withTimeoutOrNull(request.budget.remaining) { hashStage(request, maxVideoBytes, oneVideo, newestFirst) }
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
        scheduler.rearm(current)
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
                val gaveWay = pipeline(request, maxVideoBytes, oneVideo, newestFirst, hashing)
                if (gaveWay.isNotEmpty()) prepareOneByOne(request, gaveWay)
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

    /** The photos whose clips gave way to this run's own video work; none when the pass stopped early or the server is out. */
    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun pipeline(
        request: BackupRunRequest,
        maxVideoBytes: Long?,
        oneVideo: OneVideo?,
        newestFirst: Boolean,
        hashing: Job,
    ): List<Pair<DeviceBackupAsset, Uuid>> = coroutineScope {
        val toPrepare = Channel<Pair<DeviceBackupAsset, Uuid>>()
        val gaveWay = Channel<Pair<DeviceBackupAsset, Uuid>>(Channel.UNLIMITED)
        val stoppedEarly = AtomicBoolean(false)
        launch {
            try {
                dedupeStage(request, maxVideoBytes, oneVideo, newestFirst, hashing, toPrepare)
            } finally {
                toPrepare.close()
            }
        }
        val preparers = List(PREPARE_PARALLELISM) {
            // Launched, not withContext: a cancel on the way out of withContext would drop prepare's gave-way answer.
            launch(BackgroundVideoWork) {
                for ((row, uniqueId) in toPrepare) {
                    if (!mayPrepare(row, request)) {
                        stoppedEarly.store(true)
                        toPrepare.cancel()
                        return@launch
                    }
                    if (prepare(row, uniqueId)) gaveWay.trySend(row to uniqueId)
                }
            }
        }
        hashing.join()
        preparers.joinAll()
        gaveWay.close()
        if (stoppedEarly.load() || outageThisPass.load()) emptyList() else gaveWay.toList()
    }

    /** One at a time, after the pass: the video work they gave way to has ended, and none of them can give way again. */
    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun prepareOneByOne(request: BackupRunRequest, rows: List<Pair<DeviceBackupAsset, Uuid>>) {
        Logger.i(tag = TAG) { "again for the ${rows.size} photos that gave way to this run's video work" }
        withContext(BackgroundVideoWork) {
            for ((row, uniqueId) in rows) {
                if (outageThisPass.load() || !mayPrepare(row, request)) return@withContext
                prepare(row, uniqueId)
            }
        }
    }

    private suspend fun mayPrepare(row: DeviceBackupAsset, request: BackupRunRequest): Boolean =
        !request.budget.isExpired && timed(BackupStage.WaitForRoom) { awaitUploadRoom(row, request.isInteractive) } && !isStorageFull(false)

    private suspend fun hashStage(request: BackupRunRequest, maxVideoBytes: Long?, oneVideo: OneVideo?, newestFirst: Boolean) {
        val claimed = mutableSetOf<String>()
        var waitForExportRoom = true
        coroutineScope {
            val slots = Channel<DeviceBackupAsset>()
            repeat(HASH_PARALLELISM) {
                launch {
                    for (row in slots) hash(row)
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
                    slots.send(row)
                }
            }
            slots.close()
        }
    }

    private suspend fun hash(row: DeviceBackupAsset) {
        guarded(row) {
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
    ) {
        val checked = mutableSetOf<String>()
        // Pages on from where it got to, so rows seen and still due aren't read again each batch. Back to the top after a
        // wait, after a video, and at the end of a scan that found rows, so a row hashed behind the page goes in order.
        var after: DuePosition? = null
        var foundSinceTop = false
        var hashingDoneAtTop = false
        var changesAtTop = ledger.changes.value
        while (!request.budget.isExpired) {
            if (after == null) {
                // Read before the query: a hash landing just after it must not look like the last word.
                hashingDoneAtTop = hashing.isCompleted
                changesAtTop = ledger.changes.value
                foundSinceTop = false
            }
            val page = ledger.dueAfter(BackupState.Hashed, maxVideoBytes, DEDUPE_BATCH, newestFirst, after)
            if (page.isEmpty()) {
                // A whole scan from the top found nothing new.
                if (!foundSinceTop) {
                    if (hashingDoneAtTop) return
                    val since = changesAtTop
                    coroutineScope {
                        val waiter = launch { ledger.changes.first { it != since } }
                        select { waiter.onJoin {}; hashing.onJoin {} }
                        waiter.cancel()
                    }
                }
                after = null
                continue
            }
            after = page.last().duePosition()
            val due = page.filter { it.deviceAssetId !in checked }
            if (due.isEmpty()) continue
            foundSinceTop = true
            checked += due.map { it.deviceAssetId }
            val batch = due.filter { oneVideo?.takes(it) != false }
            if (batch.isEmpty()) continue
            val ids = batch.associateWith { Uuid.parse(it.uniqueId!!) }
            val existing = try {
                timed(BackupStage.ServerCheck) { dedupe.existing(ids.values.toList()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not knowing means not uploading: a failed check can't prove the photo isn't there.
                Logger.w(tag = TAG, throwable = e) { "dedupe check failed" }
                val reason = e.message ?: "dedupe check failed"
                if (e.isOutage()) {
                    deferForOutage(batch, reason)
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
                        // A video holds a preparer for minutes: photos hashed meanwhile go next.
                        if (row.mediaType == BackupMediaType.Video.code) after = null
                        continue
                    }
                }
                hasher.forget(row.deviceAssetId)
            }
        }
    }

    /** True when the photo's clip gave way to this run's own video work, which ends within the run. */
    private suspend fun prepare(row: DeviceBackupAsset, uniqueId: Uuid): Boolean {
        val isVideo = BackupMediaType.ofCode(row.mediaType) == BackupMediaType.Video
        results.onPreparing(uniqueId, isVideo)
        var gaveWayToThisRun = false
        try {
            guarded(row) {
                if (isVideo) {
                    crashGuarded(row, uniqueId) { handOff(row, uniqueId, Unguarded) } ?: ledger.markCrashedPreparing(row.deviceAssetId)
                } else {
                    var clipHeld = false
                    handOff(row, uniqueId) { transcode ->
                        // A clip doesn't wait out a video's whole hand-off: the photo comes back once the video is done.
                        if (videoPrepare.isLocked) {
                            gaveWayToThisRun = true
                            throw VideoWorkYieldedException()
                        }
                        crashGuarded(row, uniqueId, transcode).also { clipHeld = it == null }
                    }
                    // Queued without its clip: a later resend tries the clip again.
                    if (clipHeld) ledger.prepareEnded(uniqueId)
                }
            }
        } finally {
            results.onPrepareEnded(uniqueId)
        }
        return gaveWayToThisRun
    }

    // One at a time, so a process death points at the transcode that ran and no other. Null once earlier tries never ended.
    private suspend fun <T : Any> crashGuarded(row: DeviceBackupAsset, uniqueId: Uuid, block: suspend () -> T): T? = videoPrepare.withLock {
        coroutineScope {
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

    private suspend inline fun guarded(row: DeviceBackupAsset, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AssetPermanentlyUnavailableException) {
            ledger.markSkipped(row.deviceAssetId, e.reason)
        } catch (e: AssetNotOnDeviceException) {
            ledger.deferUntilOnDevice(row)
        } catch (e: VideoWorkYieldedException) {
            // Left due: the retry after the pass or the next run sends it.
            Logger.d(tag = TAG) { "asset ${row.deviceAssetId} gave way to other video work" }
        } catch (e: Exception) {
            // Every other photo would fail the same way: the run stops, and the photo isn't charged.
            if (e.isMissingDriveKey()) throw DriveKeyLost()
            Logger.w(tag = TAG, throwable = e) { "asset ${row.deviceAssetId} failed in state ${row.state}" }
            val reason = e.message ?: e::class.simpleName.orEmpty()
            // The drive key is read from the server before a photo is locked: its failure says nothing about the photo.
            if (e is NetworkException || (e is ZkKeyStore.DriveKeysNotRead && (e.cause as? Exception)?.isOutage() == true)) deferForOutage(listOf(row), reason)
            // A full phone fails the write, not the photo; the watcher pauses the run.
            else if (!probe.state().isPhoneStorageLow) ledger.recordFailure(row, reason)
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun deferForOutage(rows: List<DeviceBackupAsset>, reason: String) {
        outageThisPass.store(true)
        ledger.deferForOutage(rows, reason)
    }

    /** Small batches, so a whole library is never encrypted up front. False: nothing is moving, so stop until a later run. */
    private suspend fun awaitUploadRoom(row: DeviceBackupAsset, interactive: Boolean): Boolean {
        // Videos stay on the Outbox whatever the uploader's own limit.
        val isVideo = BackupMediaType.ofCode(row.mediaType) == BackupMediaType.Video
        while (true) {
            val outboxHasRoom = !isVideo || results.unsettled.value.size < MAX_OUTBOX_HANDED_OFF
            // Rows the Outbox is backing off don't hold up the rest; twice the limit stops an outage staging the library.
            val hasRoom = ledger.sendingCount() < uploader.maxHandedOff && ledger.handedOffCount() < uploader.maxHandedOff * 2
            if (hasRoom && outboxHasRoom) return true
            val waitingIsUseful = if (uploader.outlivesProcess) interactive else results.unsettled.value.isNotEmpty()
            if (!waitingIsUseful || !awaitActivity()) return false
        }
    }

    private suspend fun awaitUploadsSettled(request: BackupRunRequest): Boolean {
        val budget = request.budget
        if (budget.isExpired) return results.unsettled.value.isEmpty()
        val waitForSends = request.isInteractive && uploader.outlivesProcess
        return withTimeoutOrNull(budget.remaining) {
            while (results.unsettled.value.isNotEmpty() || (waitForSends && ledger.uploadingCount() > 0)) {
                if (!awaitActivity()) return@withTimeoutOrNull false
            }
            true
        } ?: false
    }

    private suspend fun awaitActivity(): Boolean = withTimeoutOrNull(NO_PROGRESS_LIMIT) {
        combine(results.progress, results.unsettled, ledger.changes) { _, _, _ -> Unit }.drop(1).first()
        true
    } ?: false

    companion object {
        private const val TAG = "PhotoBackupRun"
        private const val DELETED_FOR_GOOD = "deleted for good from the bin"
        private const val HASH_PARALLELISM = 3
        private const val HASH_BATCH = 16
        private const val PREPARE_PARALLELISM = 2
        private val DRIVE_CHECK_LIMIT = 15.seconds
        private const val MAX_UNFINISHED_PREPARES = 2
        private const val MAX_FAILURES_SHOWN = 20
        private val NO_PROGRESS_LIMIT: Duration = 2.minutes
        private val STATUS_REFRESH_GAP: Duration = 1.seconds
        private val NETWORK_RECHECK: Duration = 5.seconds
        private val DEVICE_PAUSES = setOf(BackupPauseReason.PhoneStorageLow, BackupPauseReason.TooHot)
        private val PAUSES_MID_RUN = DEVICE_PAUSES + BackupPauseReason.WaitingForWifi

        val WORKER_BUDGET: Duration = 9.minutes
    }
}

private class DriveKeyLost : Exception("the Photos drive key is missing")

private fun Exception.isOutage(): Boolean = FailureKind.of(this).clearsUpByItself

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
