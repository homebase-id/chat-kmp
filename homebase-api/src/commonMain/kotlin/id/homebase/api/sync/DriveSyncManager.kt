package id.homebase.api.sync

import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.CollectionQueryParamSection
import id.homebase.api.client.drives.CollectionSectionResultOptions
import id.homebase.api.client.drives.QueryBatchCollectionRequest
import id.homebase.api.client.drives.QueryBatchCollectionSection
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.QueryBatchSectionStatus
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

class DriveSyncManager(
    private val driveQueryProvider: DriveQueryProvider,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val databaseManager: DatabaseManager,
    // Mandatory drives this app always syncs (chat, contacts, ...). The list is an
    // invariant of the sync engine — encoded in the constructor rather than passed at
    // each start() so that no caller can forget them. Mounting happens via
    // [ensureMandatoryMounted], which the auth flow calls right after credentials become
    // valid (before the WebSocket handshake), so these drives appear in [driveStatuses]
    // independently of WS state.
    private val mandatoryDrives: Map<Uuid, String>,
    // Per-drive fresh-sync overrides, keyed by drive alias — same key space as
    // [mandatoryDrives]. An absent key means the default policy (sync everything). Assembled in
    // homebase-core's AppModule where chat-specific fileTypes are visible; this layer
    // stays drive-agnostic.
    private val driveSyncPolicies: Map<Uuid, DriveSyncPolicy> = emptyMap(),
    // Ordered drives placed FIRST in the syncAll collection (first claim on the greedy budget) and
    // LAST (only the remainder; a big backlog continues per-drive). Same key space as
    // [mandatoryDrives], assembled in AppModule; this layer stays drive-agnostic.
    private val collectionHead: List<Uuid> = emptyList(),
    private val collectionTail: List<Uuid> = emptyList(),
    // An app's own drive: synced on its sign-in, outside Chat's collection.
    private val appQuery: (Uuid) -> DriveQueryProvider? = { null },
    private val appSignedIn: (Uuid) -> Boolean = { true },
    private val loadAppSignIns: suspend () -> Unit = {},
    private val syncedOnceOpened: Set<Uuid> = emptySet(),
    // The drive whose missing cursor makes a session a first load, and the drives the chat list waits for besides it.
    private val firstLoadOf: Uuid? = null,
    private val firstLoadAlso: Set<Uuid> = emptySet(),
) {
    // Immutable map reference — always replaced, never mutated in-place, preventing CME.
    // All writes are serialized via driveSyncsMutex, which provides the happens-before
    // guarantee needed for non-mutex readers (syncDrive, pause, clearStorage).
    private var driveSyncs: Map<Uuid, DriveSync> = emptyMap()
    private val driveSyncsMutex = Mutex()

    @kotlin.concurrent.Volatile private var _isRunning = false

    /**
     * Whether [start] has flipped the manager into the running state. Read-only for
     * external callers (the snapshot logging in [AuthConnectionCoordinator] uses this).
     */
    val isRunning: Boolean get() = _isRunning

    // Set by clearStorage(), consumed by the next start(). Lets a freshly constructed
    // DriveSync detect and loudly complain if a cursor survived logout.
    @kotlin.concurrent.Volatile private var expectFreshCursors = false

    private val _driveStatuses = MutableStateFlow<Map<Uuid, DriveStatus>>(emptyMap())
    val driveStatuses: StateFlow<Map<Uuid, DriveStatus>> = _driveStatuses.asStateFlow()

    private val _deniedDrives = MutableStateFlow<Map<Uuid, String>>(emptyMap())

    /** Own drives unmounted this session for a missing grant, by id with their labels: until mounted again, unmounted on purpose, or [stop]. */
    val deniedDrives: StateFlow<Map<Uuid, String>> = _deniedDrives.asStateFlow()

    // The drives of [syncedOnceOpened] opened since the sign-in, mounted by then or not.
    private val opened = MutableStateFlow<Set<Uuid>>(emptySet())

    internal fun waits(driveId: Uuid) = driveId in syncedOnceOpened && driveId !in opened.value

    val drivesWait: Boolean get() = syncedOnceOpened.isNotEmpty()

    fun firstSync(driveIds: List<Uuid>): Flow<FirstSync> =
        combine(_driveStatuses, _deniedDrives) { statuses, denied -> firstSync(driveIds, statuses, denied) }.distinctUntilChanged()

    fun firstSyncNow(driveIds: List<Uuid>): FirstSync = firstSync(driveIds, _driveStatuses.value, _deniedDrives.value)

    private fun firstSync(driveIds: List<Uuid>, statuses: Map<Uuid, DriveStatus>, denied: Map<Uuid, String>): FirstSync =
        driveIds.filter { it in syncedOnceOpened }.map {
            statuses[it]?.firstSync ?: if (it in denied) FirstSync.Failed(FailureKind.PermissionDenied) else FirstSync.NotMounted
        }.together()

    private val _firstLoad = MutableStateFlow<FirstLoad>(FirstLoad.NotOne)

    /** The one place that says whether this session is a first load and whether it is ready: the chat list and the login screen read it. */
    val firstLoad: StateFlow<FirstLoad> = _firstLoad.asStateFlow()

    // Whether this session's first sync has said which it is. Under [driveSyncsMutex].
    private var firstLoadDecided = false

    val syncState: StateFlow<SyncState> = _driveStatuses
        .map { computeSyncState(it) }
        .stateIn(scope, SharingStarted.Eagerly, SyncState.Idle)

    init {
        scope.launch {
            var previous: SyncState = SyncState.Idle
            syncState.collect { current ->
                if (previous::class != current::class) {
                    Logger.i(tag = "DriveSync") {
                        "syncState ${previous::class.simpleName} -> ${current::class.simpleName}"
                    }
                }
                when {
                    previous !is SyncState.Syncing && current is SyncState.Syncing ->
                        eventBus.emit(BackendEvent.SyncAllStarted)
                    previous is SyncState.Syncing && current is SyncState.Completed ->
                        eventBus.emit(BackendEvent.SyncAllStopped(BackendEvent.SyncAllResult.Success))
                    previous is SyncState.Syncing && current is SyncState.Failed ->
                        eventBus.emit(BackendEvent.SyncAllStopped(BackendEvent.SyncAllResult.Failure))
                    previous !is SyncState.Idle && current is SyncState.Idle ->
                        eventBus.emit(BackendEvent.SyncAllStopped(BackendEvent.SyncAllResult.Cancelled))
                }
                previous = current
            }
        }

        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    is BackendEvent.DriveEvent.Started       -> updateState(event.driveId) {
                        it.copy(state = DriveState.Synchronizing(), waiting = false)
                    }
                    is BackendEvent.DriveEvent.Progress -> {
                        // Only advance during an active sync (Started already fired).
                        // A stray Progress shouldn't re-animate a Completed/Failed drive,
                        // and we never want the count to go backwards mid-sync.
                        val current = _driveStatuses.value[event.driveId]?.state
                        if (current is DriveState.Synchronizing && event.totalCount >= current.count) {
                            Logger.d(tag = "DriveSync") {
                                "Progress drive=${event.driveId} count=${event.totalCount}"
                            }
                            updateState(event.driveId) {
                                it.copy(state = DriveState.Synchronizing(count = event.totalCount))
                            }
                        }
                    }
                    is BackendEvent.DriveEvent.FirstPartWritten -> endFirstLoadPart(event.driveId, FirstLoadPart.Written)
                    is BackendEvent.DriveEvent.Stopped -> when (val r = event.result) {
                        is BackendEvent.DriveResult.Completed -> {
                            updateState(event.driveId) {
                                it.copy(state = DriveState.Completed(totalCount = event.totalCount), firstSyncEnded = true)
                            }
                        }
                        // A paused round: a Started handled after pause() would otherwise leave it Synchronizing.
                        is BackendEvent.DriveResult.Cancelled -> updateState(event.driveId) {
                            if (it.state is DriveState.Synchronizing) it.copy(state = DriveState.Completed(totalCount = event.totalCount)) else it
                        }
                        // No timer retry: a reconnect, a peer coming online, the foreground or a refresh syncs it again.
                        is BackendEvent.DriveResult.Aborted -> {
                            Logger.w(tag = "DriveSync") { "drive ${event.driveId} failed (${r.reason}): ${r.errorMessage}" }
                            updateState(event.driveId) {
                                it.copy(state = DriveState.Failed(r.errorMessage, r.reason))
                            }
                        }
                        is BackendEvent.DriveResult.PermissionDenied -> {
                            Logger.w(tag = "DriveSync") {
                                "drive ${event.driveId} denied (403) — unmounting for this session"
                            }
                            scope.launch {
                                // Chat's extend-permissions dialog can't give another app's drive what its app lacks.
                                if (denyDrive(event.driveId) && appQuery(event.driveId) == null) {
                                    eventBus.emit(BackendEvent.DriveAuthorizationFailed("drive ${event.driveId} denied (403)"))
                                }
                            }
                        }
                    }.also { endFirstLoadPart(event.driveId, FirstLoadPart.Ended) }
                    // Our own reconnect runs syncAll already.
                    is BackendEvent.PeerOnline -> if (_isRunning) scope.launch { syncAllFailed(owner = event.ownerOdinId) }
                    else -> Unit
                }
            }
        }
    }

    /** Decided once per session, before its first round starts. */
    private fun beginFirstLoad(mounted: List<Pair<Uuid, DriveSync>>) {
        if (firstLoadDecided) return
        firstLoadDecided = true
        if (mounted.firstOrNull { it.first == firstLoadOf }?.second?.hasCursor != false) return
        // A drive whose round can't start would never end.
        val awaited = mounted.filter { (driveId, sync) -> driveId.opensTheList && !sync.isRemote && appSignedIn(driveId) && !waits(driveId) }
            .mapTo(HashSet()) { it.first }
        _driveStatuses.update { statuses ->
            statuses.mapValues { (driveId, status) -> if (driveId in awaited) status.copy(firstLoadPart = FirstLoadPart.Awaited) else status }
        }
        _firstLoad.value = FirstLoad.Running
        settleFirstLoad()
    }

    private val Uuid.opensTheList: Boolean get() = this == firstLoadOf || this in firstLoadAlso

    /** [driveId] null: every drive's. */
    private fun endFirstLoadPart(driveId: Uuid?, how: FirstLoadPart) {
        if (_firstLoad.value != FirstLoad.Running) return
        _driveStatuses.update { statuses ->
            statuses.mapValues { (id, status) ->
                if ((driveId == null || id == driveId) && status.firstLoadPart == FirstLoadPart.Awaited) status.copy(firstLoadPart = how) else status
            }
        }
        settleFirstLoad()
    }

    private fun settleFirstLoad() {
        val statuses = _driveStatuses.value
        if (statuses.values.any { it.firstLoadPart == FirstLoadPart.Awaited }) return
        _firstLoad.compareAndSet(FirstLoad.Running, FirstLoad.Ready(listWritten = statuses[firstLoadOf]?.firstLoadPart == FirstLoadPart.Written))
    }

    private fun updateState(driveId: Uuid, transform: (DriveStatus) -> DriveStatus) {
        _driveStatuses.update { current ->
            val existing = current[driveId] ?: return@update current
            current + (driveId to transform(existing))
        }
    }

    /**
     * Register the mandatory drives ([mandatoryDrives]) into [driveSyncs] so they
     * surface in [driveStatuses] as [DriveState.Initialized]. Safe to call before
     * [start]; the network kick is deferred until [start] flips [_isRunning] true
     * and the caller invokes [syncAll]. Idempotent — repeat invocations are no-ops
     * via [mountDrive]'s alreadyExists guard.
     *
     * Called by [AuthConnectionCoordinator] right after credentials become valid
     * (before [connect]). This guarantees the mandatory drives are present
     * regardless of whether the WebSocket handshake ever completes.
     */
    suspend fun ensureMandatoryMounted() {
        Logger.i(tag = "DriveSync") {
            "ensureMandatoryMounted begin (${mandatoryDrives.size} drives, driveSyncs.size=${driveSyncs.size})"
        }
        mandatoryDrives.forEach { (driveId, label) -> mountDrive(driveId, label) }
        Logger.i(tag = "DriveSync") {
            "ensureMandatoryMounted done (driveSyncs.size=${driveSyncs.size})"
        }
    }

    suspend fun start() {
        // getActiveCredentials() + null-check instead of requireActiveCredentials()
        // so a logout race can't crash the caller. Not all callers try-catch this.
        val credentials = credentialsManager.getActiveCredentials() ?: run {
            Logger.w(tag = "DriveSync") {
                "start() skipped — no active credentials (driveSyncs.size=${driveSyncs.size})"
            }
            return
        }
        Logger.i(tag = "DriveSync") {
            "start() (isRunning before=$_isRunning, driveSyncs.size=${driveSyncs.size}, " +
                "identity=${credentials.domain})"
        }

        // Catch-up loop: anything in [mandatoryDrives] that wasn't already registered
        // via [ensureMandatoryMounted] (e.g. a test that goes straight to start()) is
        // mounted here as a safety net. expectFreshCursors signalling moves into the
        // per-mount path via mountDrive() so it applies to mandatory and optional
        // drives uniformly.
        ensureMandatoryMounted()

        _isRunning = true
        expectFreshCursors = false
        Logger.i(tag = "DriveSync") {
            "start() done (isRunning=true, driveSyncs.size=${driveSyncs.size})"
        }
        // Drives registered via mountDrive() while _isRunning was false (bootstrap
        // pre-mounts, add-on activations during a paused window, or the mandatory
        // ensureMandatoryMounted above) sit in driveSyncs with their initial sync
        // deferred. The caller is expected to follow start() with syncAll(), which
        // iterates the full map and kicks each. Both production callers
        // (AuthConnectionCoordinator and BackgroundSyncOrchestrator) already do this.
    }

    /** True while [driveId] has a sync round in flight. False if not mounted. */
    suspend fun isSyncing(driveId: Uuid): Boolean =
        driveSyncsMutex.withLock { driveSyncs[driveId] }?.isSyncing() ?: false

    /** Epoch-ms when [driveId]'s last sync round finished, or 0 if none has this
     *  session (or the drive isn't mounted). */
    suspend fun lastSyncStoppedAtMs(driveId: Uuid): Long =
        driveSyncsMutex.withLock { driveSyncs[driveId] }?.lastStoppedAtMs() ?: 0L

    /**
     * [appsListening] returns once the live connection hears the other apps, or won't: an app's own drive is asked for only
     * then, so nothing arrives unseen between the two (ARCHITECT.md, "Listen first, then catch up").
     */
    suspend fun syncAll(appsListening: suspend () -> Unit = {}) {
        if (!_isRunning) {
            Logger.w(tag = "DriveSync") {
                "syncAll() skipped — not running (driveSyncs.size=${driveSyncs.size})"
            }
            return
        }
        loadAppSignIns()
        val snapshot = driveSyncsMutex.withLock { driveSyncs.toList().also(::beginFirstLoad) }

        // [collectionHead] drives go first so they get first claim on the collection's greedy budget;
        // [collectionTail] drives go last, after every small drive.
        val headOrder = collectionHead.withIndex().associate { (i, id) -> id to i - collectionHead.size }
        val tailOrder = collectionTail.withIndex().associate { (i, id) -> id to i + 1 }
        val ordered = snapshot.sortedBy { (driveId, _) -> headOrder[driveId] ?: tailOrder[driveId] ?: 0 }

        // In a first load every other own drive starts once the chat list is open. Waited for all the same.
        val firstLoadRuns = _firstLoad.value == FirstLoad.Running
        val (afterTheList, now) = ordered.partition { (driveId, sync) -> firstLoadRuns && !sync.isRemote && !driveId.opensTheList }
        val rest = scope.launch {
            if (afterTheList.isEmpty()) return@launch
            _firstLoad.first { it != FirstLoad.Running }
            syncRound(afterTheList, appsListening)
        }
        syncRound(now, appsListening)
        rest.join()
    }

    private suspend fun syncRound(drives: List<Pair<Uuid, DriveSync>>, appsListening: suspend () -> Unit) {
        // Fold the own-host drives' page-1 pulls into ONE query-batch-collection call (#1102).
        // beginBatchedRound holds each drive's sync lock across the round trip, so killroy
        // coalescing and cursor confinement keep exactly sync()'s semantics; every fallback —
        // whole-call failure, failed section, missing section — is resumeBatchedRound(null),
        // which IS today's per-drive round.
        // Remote (owner-hosted) drives can't join an own-host collection: kicked fire-and-forget
        // as before, so an offline owner never stalls the aggregate round.
        val rounds = mutableListOf<BatchedDrive>()
        // Waited for, as the collection is; a remote drive isn't, so an offline owner never stalls the round.
        val ownedByApps = mutableListOf<Pair<Uuid, DriveSync>>()
        for ((driveId, sync) in drives) {
            if (sync.isRemote) {
                sync.sync()
                continue
            }
            if (appQuery(driveId) != null) {
                ownedByApps += driveId to sync
                continue
            }
            val round = sync.beginBatchedRound() ?: continue // busy (killroy set), paused or closed
            rounds += BatchedDrive(driveId, sync, round)
        }
        val appRounds = scope.launch {
            if (ownedByApps.isEmpty()) return@launch
            appsListening()
            ownedByApps.mapNotNull { (driveId, sync) ->
                // Signed out meanwhile: no round of it will end.
                sync.sync().also { if (it == null && !sync.isSyncing()) endFirstLoadPart(driveId, FirstLoadPart.Ended) }
            }.joinAll()
        }
        if (rounds.isNotEmpty()) {
            // Manager scope, not the caller's coroutine: a cancelled caller (e.g. a ViewModel scope
            // going away mid-round) must not strand N drives holding their sync locks.
            scope.launch { runCollectionRound(rounds) }.join()
        }
        appRounds.join()
    }

    private class BatchedDrive(val driveId: Uuid, val sync: DriveSync, val round: DriveSync.BatchedRound)

    private suspend fun runCollectionRound(rounds: List<BatchedDrive>) {
        // A collection of one is a query-batch with extra wrapping — skip straight to per-drive.
        val sections = rounds.filter { it.round.request != null }
        val response = if (sections.size >= 2) {
            runCatching {
                driveQueryProvider.queryBatchCollection(
                    QueryBatchCollectionRequest(
                        queries = sections.map { bd ->
                            val pageRequest = bd.round.request!!
                            val opts = pageRequest.resultOptionsRequest
                            CollectionQueryParamSection(
                                name = bd.driveId.toString(),
                                driveId = bd.driveId,
                                queryParams = pageRequest.queryParams,
                                // maxRecords is deliberately absent: the budget is collection-level.
                                resultOptionsRequest = CollectionSectionResultOptions(
                                    cursorState = opts.cursorState,
                                    includeMetadataHeader = opts.includeMetadataHeader,
                                    includeTransferHistory = opts.includeTransferHistory,
                                    ordering = opts.ordering,
                                    sorting = opts.sorting,
                                ),
                            )
                        },
                        maxRecords = COLLECTION_BUDGET,
                    ),
                    skipUnreadable = true,
                )
            }.onFailure { e ->
                // Also reached on caller cancellation — the NonCancellable resume below still runs.
                Logger.e(tag = "DriveSync") {
                    "DriveSync collection: whole-call FAILED (${e::class.simpleName}: ${e.message}) — " +
                        "falling back to per-drive for ${sections.size} drives"
                }
            }.getOrNull()
        } else null

        val byName = response?.results?.associateBy { it.name }
        var ok = 0
        var exhausted = 0
        val failed = mutableListOf<String>()

        // Every begun drive MUST be resumed — its sync lock is held until the resumed round's
        // finally releases it. NonCancellable so a cancelled round can't strand a locked drive.
        val jobs = withContext(NonCancellable) {
            rounds.map { bd ->
                val label = _driveStatuses.value[bd.driveId]?.label ?: "?"
                val section = byName?.get(bd.driveId.toString())
                val prefetch = when {
                    section == null -> {
                        if (byName != null && bd.round.request != null) {
                            failed += label
                            Logger.w(tag = "DriveSync") {
                                "DriveSync collection: section=$label(${bd.driveId}) MISSING from response — " +
                                    "falling back to per-drive"
                            }
                        }
                        null
                    }

                    section.isFailure -> {
                        failed += label
                        Logger.w(tag = "DriveSync") {
                            "DriveSync collection: section=$label(${bd.driveId}) ${section.describeFailure()} — " +
                                "falling back to per-drive"
                        }
                        null
                    }

                    else -> {
                        if (section.status == QueryBatchSectionStatus.BudgetExhausted) exhausted++ else ok++
                        section.toQueryBatchResponse()
                    }
                }
                bd.sync.resumeBatchedRound(bd.round, prefetch)
            }
        }
        if (response != null) {
            Logger.i(tag = "DriveSync") {
                "DriveSync collection: requested=${sections.size} ok=$ok budgetExhausted=$exhausted " +
                    "failed=${failed.size}${if (failed.isEmpty()) "" else "(${failed.joinToString()})"}" +
                    (rounds.size - sections.size).let { if (it > 0) " plain=$it" else "" }
            }
        }
        jobs.joinAll()
    }

    private fun QueryBatchCollectionSection.toQueryBatchResponse() = QueryBatchResponse(
        name = name,
        invalidDrive = invalidDrive,
        queryTime = queryTime,
        includeMetadataHeader = includeMetadataHeader,
        cursorState = cursorState,
        searchResults = searchResults,
        hasMoreRows = hasMoreRows,
    )

    /** Syncs again each drive whose last round failed in a way that clears up by itself: for a reconnect or the foreground. */
    suspend fun syncAllFailed(owner: OdinId? = null) {
        if (!_isRunning) return
        val failedIds = drivesToSyncAgain(_driveStatuses.value, owner)

        val jobs = driveSyncsMutex.withLock { failedIds.mapNotNull { driveSyncs[it] } }
            .mapNotNull { it.sync() }
        jobs.joinAll()
    }

    fun syncDrive(driveId: Uuid) {
        if (!_isRunning) {
            Logger.w(tag = "DriveSync") {
                "syncDrive($driveId) skipped — not running (driveSyncs.size=${driveSyncs.size})"
            }
            return
        }
        val d = driveSyncs[driveId] ?: throw Exception("syncDrive() invalid driveId: $driveId")
        d.sync()
    }

    fun openDrive(driveId: Uuid) {
        if (driveId !in syncedOnceOpened || driveId in opened.getAndUpdate { it + driveId }) return
        Logger.i(tag = "DriveSync") { "openDrive($driveId)" }
        driveSyncs[driveId]?.sync()
    }

    /** [resyncDrive] without waiting for the drive's round in progress. */
    fun resyncDriveLater(driveId: Uuid) {
        scope.launch { resyncDrive(driveId) }
    }

    /** Reads [driveId] again from the start: files it couldn't read before may be readable now. */
    suspend fun resyncDrive(driveId: Uuid) {
        // Not mounted in this process: the next mount still has to start from the beginning.
        val sync = driveSyncsMutex.withLock { driveSyncs[driveId] } ?: run {
            CursorStorage(databaseManager, driveId).deleteCursor()
            return
        }
        sync.forgetCursor()
        // Remounted while the round held the cursor: the new one may have loaded the old cursor.
        if (driveSyncsMutex.withLock { driveSyncs[driveId] } !== sync) return resyncDrive(driveId)
        if (_isRunning) sync.sync()
    }

    fun pause() {
        Logger.i(tag = "DriveSync") {
            "pause() (isRunning before=$_isRunning, driveSyncs.size=${driveSyncs.size})"
        }
        _isRunning = false
        driveSyncs.values.forEach { it.cancel() }
        _driveStatuses.update { statuses ->
            statuses.mapValues { (_, status) ->
                if (status.state is DriveState.Synchronizing)
                    status.copy(state = DriveState.Completed())
                else status
            }
        }
        // A round that hadn't begun is cut off like one that had.
        endFirstLoadPart(driveId = null, FirstLoadPart.Ended)
    }

    suspend fun stop() {
        Logger.i(tag = "DriveSync") {
            "stop() (isRunning before=$_isRunning, driveSyncs.size=${driveSyncs.size})"
        }
        _isRunning = false
        val old = driveSyncsMutex.withLock {
            val snapshot = driveSyncs
            driveSyncs = emptyMap()
            _deniedDrives.value = emptyMap()
            _driveStatuses.value = emptyMap()
            opened.value = emptySet()
            _firstLoad.value = FirstLoad.NotOne
            firstLoadDecided = false
            snapshot
        }

        old.values.forEach { it.close() }
    }

    /**
     * Mounts a drive into the sync engine. Idempotent — repeat calls for the
     * same `driveId` are no-ops and return `false`.
     *
     * Splits cleanly into "register" (in-memory bookkeeping — always runs once
     * credentials exist) and "kick a sync" (network I/O — only runs while the
     * manager is in the running state). A drive registered while paused/not-
     * yet-started is picked up by the next [start]'s catch-up loop.
     *
     * @return `true` if this call actually registered a new drive, `false` if
     *   the drive was already mounted (or could not be mounted because
     *   credentials are missing / construction failed). Callers like
     *   [AuthConnectionCoordinator.mountDrive] use the return value to decide
     *   whether to trigger a WebSocket-subscription refresh — redundant mount
     *   calls (e.g. from a ViewModel reacting to driveStatuses) must NOT cause
     *   a reconnect, or they will tear down an in-flight WS handshake.
     */
    /** [onlyIfDenied]: mount only while [driveId] is still in [deniedDrives], checked under the lock, so an unmount on purpose since then wins. */
    suspend fun mountDrive(driveId: Uuid, label: String, ownerOdinId: OdinId? = null, onlyIfDenied: Boolean = false): Boolean {
        // getActiveCredentials() instead of requireActiveCredentials() — a logout
        // race during add-on activation should be a deferred mount, not a crash.
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: run {
            Logger.w(tag = "DriveSync") {
                "mountDrive($driveId, $label) skipped — no active credentials"
            }
            return false
        }

        // expectFreshCursors is set by clearStorage() (logout) and consumed by the
        // next batch of mounts. Applies to mandatory AND optional drives so a
        // surviving cursor on any of them is logged loudly. start() resets the flag
        // once all post-login mounts are done.
        val freshLogin = expectFreshCursors

        // The alreadyExists check and the insertion happen inside the same
        // mutex block so two parallel mountDrive calls for the same driveId
        // can't both pass the guard and register twice. Withdraws the
        // alreadyExists race that was previously possible.
        val sync = driveSyncsMutex.withLock {
            val sizeBefore = driveSyncs.size
            if (onlyIfDenied && driveId !in _deniedDrives.value) return false
            if (driveSyncs.containsKey(driveId)) {
                Logger.w(tag = "DriveSync") {
                    "mountDrive($driveId, $label) — already mounted, no-op (driveSyncs.size=$sizeBefore)"
                }
                return false
            }
            val newSync = try {
                DriveSync(
                    identityId = identityId,
                    driveId = driveId,
                    // A peer's drive goes on this app's peer route, whatever its alias.
                    driveQueryProvider = { (if (ownerOdinId == null) appQuery(driveId) else null) ?: driveQueryProvider },
                    databaseManager = databaseManager,
                    eventBus = eventBus,
                    scope = scope,
                    expectFreshCursor = freshLogin,
                    policy = driveSyncPolicies[driveId] ?: DriveSyncPolicy(),
                    ownerOdinId = ownerOdinId,
                    running = { _isRunning && (ownerOdinId != null || appSignedIn(driveId) && !waits(driveId)) },
                )
            } catch (e: CancellationException) {
                // Don't swallow cancellation — let the caller's scope tear down cleanly.
                throw e
            } catch (e: Exception) {
                Logger.e(tag = "DriveSync", throwable = e) {
                    "mountDrive($driveId, $label) — construction failed: ${e.message}"
                }
                return false
            }
            driveSyncs = driveSyncs + (driveId to newSync)
            _deniedDrives.update { it - driveId }
            _driveStatuses.update {
                val ownedByApp = ownerOdinId == null && appQuery(driveId) != null
                val waits = ownerOdinId == null && driveId in syncedOnceOpened
                it + (driveId to DriveStatus(
                    driveId, label, DriveState.Initialized, ownerOdinId = ownerOdinId, ownedByApp = ownedByApp, waiting = waits, firstSyncEnded = !waits,
                    inFirstLoad = ownerOdinId == null && driveId.opensTheList,
                ))
            }
            Logger.i(tag = "DriveSync") {
                "mountDrive($driveId, $label) registered " +
                    "(driveSyncs.size=$sizeBefore -> ${sizeBefore + 1}, freshLogin=$freshLogin, isRunning=$_isRunning)"
            }
            newSync
        }

        // Defer the network kick if the manager isn't running yet — start()'s
        // catch-up loop will pick it up when isRunning flips true.
        if (_isRunning) sync.sync()
        return true
    }

    /**
     * Removes a drive from active sync for the current session, on purpose, and forgets any denial of it.
     * Does NOT modify [DriveRegistry]. A drive taken down for a missing grant goes through [denyDrive] instead.
     */
    suspend fun unmountDrive(driveId: Uuid) {
        unmount(driveId, denied = false)
    }

    /**
     * [unmountDrive] for a missing grant: an own drive is kept in [deniedDrives] so a grant given back mounts it
     * again. True when it was an own drive this took down; a peer owner's says nothing about this app's grants.
     */
    suspend fun denyDrive(driveId: Uuid): Boolean = unmount(driveId, denied = true)

    // Under the lock with the unmount, so a stop() or an unmount on purpose can't land between them and be undone.
    private suspend fun unmount(driveId: Uuid, denied: Boolean): Boolean {
        val (sync, own) = driveSyncsMutex.withLock {
            val s = driveSyncs[driveId]
            driveSyncs = driveSyncs - driveId
            val own = _driveStatuses.value[driveId]?.takeIf { s != null && !it.isRemote }
            _deniedDrives.update {
                when {
                    !denied -> it - driveId
                    own != null -> it + (driveId to own.label)
                    else -> it // Already gone: an earlier denial's record stays.
                }
            }
            // With the sync, or a mount landing between them would lose its status.
            if (s != null) _driveStatuses.update { it - driveId }
            s to own
        }
        sync ?: return false
        sync.close()
        settleFirstLoad()
        Logger.i(tag = "DriveSync") { "unmountDrive($driveId${if (denied) ", denied" else ""})" }
        return denied && own != null
    }

    // Runs under NonCancellable because the typical caller is
    // YouAuthFlowManager.logout() on SettingsViewModel.viewModelScope, and that scope is
    // cancelled as soon as the auth-state flip to Unauthenticated tears the settings
    // screen down. Without this, the wipe would be interrupted mid-flight and leave the
    // KeyValue / Outbox / AppNotifications / ConnectionCache tables stale across logins.
    suspend fun clearStorage() = withContext(NonCancellable) {
        val snapshot = driveSyncsMutex.withLock { driveSyncs.values.toList() }

        // Zero per-drive in-memory state (cursor fields) before the SQL wipe so no
        // DriveSync can lazily re-materialize a cursor from a row that's about to be
        // dropped.
        snapshot.forEach { it.resetInMemoryState() }

        // One DROP + CREATE + VACUUM of every table in OdinDatabase. Replaces the
        // previous per-table deleteAll() chain, which was observed leaving Outbox
        // rows across logout/login with their retry counters intact. DROP is the
        // unforgeable variant — open transactions, stale caches, and stray driver
        // references can't carry rows across it. Verification probes inside
        // wipeAndRecreate() log an error if either of those loopholes actually fires.
        databaseManager.wipeAndRecreate()

        // Signal the next start() that any cursor it finds is a bug.
        expectFreshCursors = true
    }

    companion object {
        /** Global record budget for the syncAll collection call — greedy in-order fill server-side.
         *  1000 is the server's clamp ceiling; asking for more would be silently reduced. */
        private const val COLLECTION_BUDGET = 1000
    }
}

/** [owner]: only that peer's drives, for its WebSocket coming online; null for every drive. */
internal fun drivesToSyncAgain(statuses: Map<Uuid, DriveStatus>, owner: OdinId?): Set<Uuid> = statuses
    .filter { (_, status) -> (status.state as? DriveState.Failed)?.reason?.clearsUpByItself == true && (owner == null || status.ownerOdinId == owner) }
    .keys
