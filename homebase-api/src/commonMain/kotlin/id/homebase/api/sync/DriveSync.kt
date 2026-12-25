package id.homebase.api.sync

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.FailureKind
import id.homebase.api.client.causes
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.coroutines.supervisedScope
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import id.homebase.api.common.time.UnixTimeUtc
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.measureTimedValue
import kotlin.uuid.Uuid

// Only DriveSyncManager runs a drive's sync (ADDING_ADDON_APPS.md): an app mounts its drive, it doesn't sync it.
class DriveSync internal constructor(
    private val identityId: Uuid,
    private val driveId: Uuid,
    // Asked for each round: which sign-in reads the drive can change.
    private val driveQueryProvider: () -> DriveQueryProvider,
    private val databaseManager: DatabaseManager,
    private val eventBus: EventBus,
    scope: CoroutineScope? = null,
    expectFreshCursor: Boolean = false,
    private val policy: DriveSyncPolicy = DriveSyncPolicy(),
    // Owning identity when this drive is hosted on a peer (a community owner); null for the
    // logged-in user's own drives. When set, the sync pull is brokered over peer (queryBatch routes
    // to /peer/$ownerOdinId/...). Rows still land under the local-user [identityId] — the community
    // driveId is a globally-unique GUID so it can never collide with own-drive rows.
    private val ownerOdinId: OdinId? = null,
    // False while the manager is paused: a sync asked for then comes from a stale snapshot.
    private val running: () -> Boolean = { true },
) {
    // Background work is Network and DB bound, so using IO
    private val scope = scope ?: supervisedScope("drive-sync")
    private var cursor: QueryBatchCursor?
    private val mutex = Mutex()
    private var batchSize = 500 // Balanced starting point
    private var fileHeaderProcessor = MainIndexMetaHelpers.HomebaseFileProcessor(databaseManager)
    @kotlin.concurrent.Volatile private var job: Job? = null
    private val killroy = atomic(false)
    // cancel() bumps it, so a round launched before a cancel but not yet started doesn't run.
    private val cancels = atomic(0)

    // True while a sync round is actively running (from acquiring the sync
    // lock until launchRound's finally releases it). Distinct from
    // [isJobRunning], which can momentarily read false between a round's
    // finally and a killroy-triggered recursive re-sync. Consumers that
    // need "is the drive mid-sync right now" (e.g. deferring a write that
    // would race the sync's DB writes) should read this.
    private val syncing = atomic(false)

    // Epoch-ms when the last sync round finished (launchRound's finally). 0 = no
    // round has completed this session. Consumers gate "is the drive quiet yet"
    // on this together with [syncing] (e.g. the lastRead flush waits a short
    // window after a round so the post-Stopped reload has reconciled).
    private val lastStoppedAt = atomic(0L)

    //TODO: Consider having a (readable) "last modified" which holds the largest timestamp of last-modified

    init {
        val cursorStorage = CursorStorage(databaseManager, driveId)
        cursor = cursorStorage.loadCursor(expectFresh = expectFreshCursor)
    }


    // Reset in-memory sync state on logout. Every SQL table this drive touches is
    // wiped centrally by DatabaseManager.wipeAndRecreate(), so this method only has
    // to zero the cursor we hold in memory — without this the next session would
    // resume from a stale QueryBatchCursor that no longer matches on-disk rows.
    fun resetInMemoryState() {
        cursor = null
        caughtUp = false
    }

    /** Forgets where this drive's sync got to, so the next round reads it from the start. */
    suspend fun forgetCursor() = mutex.withLock {
        cursor = null
        CursorStorage(databaseManager, driveId).deleteCursor()
    }

    fun isJobRunning(): Boolean {
        return job != null
    }

    /** True while this drive is actively syncing (a round is in flight). */
    fun isSyncing(): Boolean = syncing.value

    /** Epoch-ms when the last sync round finished, or 0 if none has this session. */
    fun lastStoppedAtMs(): Long = lastStoppedAt.value

    @kotlin.concurrent.Volatile private var closed = false

    /** Pauses: the round in flight reports Cancelled, and the drive syncs again when asked. */
    fun cancel() {
        killroy.value = false
        cancels.incrementAndGet()
        job?.cancel()
    }

    /** For logout and unmount: no round starts or reports again, or it would reload data the services let go of. */
    fun close() {
        closed = true
        cancel()
    }

    // sync() spawn a thread unless it's already working. Returns a pointer to the
    // Job created, or null if the drive is closed, paused or already syncing. You can check if a
    // job is running by calling isJobRunning()
    fun sync(): Job? {
        if (closed || !running()) return null
        if (!mutex.tryLock()) {
            killroy.value = true // Atomic
            return null
        }
        syncing.value = true // Atomic — mirrors the sync-lock lifetime below
        return launchRound(prefetched = null)
    }

    /** True when this drive is hosted on a peer (community owner) — excluded from the own-host collection. */
    internal val isRemote: Boolean get() = ownerOdinId != null

    /** Witness that [beginBatchedRound] holds the sync lock; must be handed back to [resumeBatchedRound]. */
    internal class BatchedRound(val request: QueryBatchRequest?, val cancelsAtBegin: Int)

    /**
     * Batched-round entry: takes the sync lock and returns this round's page-1 request so
     * [DriveSyncManager.syncAll] can fold it into one query-batch-collection call. Null = a round
     * is already in flight (killroy set — identical semantics to [sync]). A null [BatchedRound.request]
     * means "hold the lock but run a plain round" (fresh sync whose policy pre-steps move the cursor
     * before page 1). The lock stays held across the collection round trip, so killroy coalescing and
     * cursor confinement keep exactly [sync]'s semantics; the caller MUST always follow up with
     * [resumeBatchedRound], on every path.
     *
     * Started is emitted HERE, not at resume — the round begins now, and the drive must show
     * Synchronizing while the collection round trip is in flight.
     */
    internal suspend fun beginBatchedRound(): BatchedRound? {
        if (closed || !running()) return null
        if (!mutex.tryLock()) {
            killroy.value = true // Atomic
            return null
        }
        syncing.value = true // Atomic
        val cancelsAtBegin = cancels.value
        eventBus.emit(BackendEvent.DriveEvent.Started(driveId))
        val prefetchable = cursor != null ||
            (policy.fullSyncWindow == null && policy.initialQueries.isEmpty())
        return BatchedRound(if (prefetchable) buildPageRequest() else null, cancelsAtBegin)
    }

    /**
     * Batched-round completion: runs the normal sync round, consuming [prefetched] as page 1 when
     * given. `prefetched = null` runs a plain per-drive round — that IS the fallback for a failed
     * or missing collection section.
     */
    internal fun resumeBatchedRound(round: BatchedRound, prefetched: QueryBatchResponse?): Job =
        launchRound(prefetched, startedEmitted = true, cancelsAtLaunch = round.cancelsAtBegin)

    // ATOMIC: a round cancelled before it starts still reaches its finally, or the lock is never released.
    // The round sets job itself: set after launch, it could overwrite the next round's.
    @OptIn(DelicateCoroutinesApi::class)
    private fun launchRound(prefetched: QueryBatchResponse?, startedEmitted: Boolean = false, cancelsAtLaunch: Int = cancels.value): Job =
        scope.launch(start = CoroutineStart.ATOMIC) {
            val me = coroutineContext[Job]
            job = me
            var result: BackendEvent.DriveResult? = null
            try {
                if (!closed && running() && cancels.value == cancelsAtLaunch) result = runRound(prefetched, startedEmitted)
                // syncAll's Started went out: without a Stopped the drive would stay Synchronizing.
                else if (startedEmitted && !closed) eventBus.emit(BackendEvent.DriveEvent.Stopped(driveId, 0, BackendEvent.DriveResult.Cancelled))
            } finally {
                if (job === me) job = null
                // Before the unlock: after it, killroy may already be the next round's.
                if (!runsAgainAfter(result)) killroy.value = false
                syncing.value = false
                lastStoppedAt.value = UnixTimeUtc().milliseconds
                mutex.unlock()
                if (killroy.value && !closed && running()) {
                    Logger.i("DriveSync: killroy triggered recursive sync for drive $driveId")
                    sync()
                }
            }
        }

    // A sync asked for during the round runs once after it, as no timer would; not after a failure that won't clear up.
    private fun runsAgainAfter(result: BackendEvent.DriveResult?) = when (result) {
        is BackendEvent.DriveResult.Aborted -> result.reason.clearsUpByItself
        BackendEvent.DriveResult.PermissionDenied -> false
        else -> true
    }

    // The single request shape for a sync page — the per-drive loop and the batched section are
    // both built here so the two paths can never drift. The collection drops maxRecords at
    // conversion (the budget is collection-level).
    private fun buildPageRequest() = QueryBatchRequest(
        queryParams = FileQueryParams(
            // we want deleted too since we resync when the socket gets a file deleted event
        ),
        resultOptionsRequest = QueryBatchResultOptionsRequest(
            maxRecords = batchSize,
            includeMetadataHeader = true,
            cursorState = cursor?.toJson(),
            includeTransferHistory = true,
            ordering = QueryBatchSortOrder.OldestFirst,
            sorting = QueryBatchSortField.AnyChangeDate
        )
    )

    private class Round {
        var totalCount = 0
        var pendingDbJob: Deferred<Unit>? = null
        var result: BackendEvent.DriveResult? = null
    }

    // One Stopped per round, sent after the batch still being written: a reload before it lands would miss it.
    private suspend fun runRound(prefetched: QueryBatchResponse?, startedEmitted: Boolean): BackendEvent.DriveResult {
        val result: BackendEvent.DriveResult
        val round = Round()
        try {
            performSync(round, prefetched, startedEmitted)
        } catch (e: CancellationException) {
            // One the round didn't ask for (its HTTP client closed) is a failure, so the drive syncs again.
            if (!currentCoroutineContext().isActive) {
                round.result = BackendEvent.DriveResult.Cancelled
                throw e
            }
            round.result = BackendEvent.DriveResult.Aborted("Sync was cut off: ${e.message}", FailureKind.Network)
        } catch (e: LocalWriteFailed) {
            round.result = dbWriteFailed(e.cause)
        } catch (e: Exception) {
            Logger.e("DriveSync: round on $driveId failed: ${e.message}")
            round.result = BackendEvent.DriveResult.Aborted("Sync failed: ${e.message}", FailureKind.of(e))
        } finally {
            withContext(NonCancellable) {
                try {
                    round.pendingDbJob?.await()
                } catch (e: CancellationException) {
                    // The batch was cancelled with its scope: there's still a round to report.
                } catch (e: Exception) {
                    // A full disk is what the user has to fix, whatever else the round hit; a 403 still unmounts.
                    if (round.result != BackendEvent.DriveResult.PermissionDenied) round.result = dbWriteFailed(e)
                }
            }
            result = round.result ?: BackendEvent.DriveResult.Completed
            if (result == BackendEvent.DriveResult.Completed) Logger.d("Drive $driveId synchronized with ${round.totalCount} records read.")
            if (!closed) eventBus.emit(BackendEvent.DriveEvent.Stopped(driveId, round.totalCount, result))
        }
        return result
    }

    private class LocalWriteFailed(override val cause: Exception) : Exception(cause)

    private fun dbWriteFailed(e: Exception): BackendEvent.DriveResult {
        Logger.e("DriveSync: DB write failed for drive $driveId: ${e.message}")
        return BackendEvent.DriveResult.Aborted("DB write failed: ${e.message ?: "unknown error"}", FailureKind.LocalDatabase)
    }

    private suspend fun performSync(round: Round, prefetched: QueryBatchResponse?, startedEmitted: Boolean) {
        // One sign-in for the whole round: the next round takes the drive's owner as it is then.
        val query = driveQueryProvider()
        var totalCount by round::totalCount
        var queryBatchResponse: QueryBatchResponse? = null
        var pendingDbJob by round::pendingDbJob
        var pendingPrefetch = prefetched

        if (!startedEmitted) eventBus.emit(BackendEvent.DriveEvent.Started(driveId))

        // Snapshot fresh-sync state BEFORE the windowed loop below mutates `cursor`.
        // Fresh = first login or a discarded stale cursor (loadCursor returned null).
        // Both policy knobs gate on this; re-reading the field later would be wrong
        // because the first windowed batch overwrites `cursor`.
        val isFreshSync = cursor == null
        if (isFreshSync) {
            // (a) Custom initial queries (e.g. the chat conversation list). These
            //     persist NO cursor, so an interruption simply re-runs them on the
            //     next fresh sync. totalCount carries forward so the windowed
            //     Progress counts continue upward (DriveSyncManager's monotonic
            //     `>= current.count` guard would otherwise swallow the first one).
            val ranAll = runWholeQueries(query, policy.initialQueries, round, clearKillroy = true)
            if (ranAll) policy.catchUp?.let { markCaughtUp(it) }

            // (b) Seed the windowed crawl floor. fromStartPoint sets paging.time
            //     only; OldestFirst makes the first page return rows changed after
            //     the floor. Subsequent pages advance via the response cursorState.
            policy.fullSyncWindow?.let { window ->
                val floor = UnixTimeUtc().addMilliseconds(-window.inWholeMilliseconds)
                cursor = QueryBatchCursor.fromStartPoint(floor)
                Logger.i("DriveSync: fresh sync on $driveId seeded window floor=${floor.milliseconds}")
            }
        } else {
            // A prefetched page 1 predates this: a change signalled meanwhile must still cause its own sync.
            policy.catchUp?.takeUnless { isCaughtUp(it) }?.let {
                if (runWholeQueries(query, it.queries, round, clearKillroy = false)) markCaughtUp(it)
            }
        }

        var retryCount = 0
        val maxRetries = 3

        while (true) {
            Logger.i("Synchronizing drive $driveId")
            val request = buildPageRequest()
            // Consume the collection-prefetched page 1 exactly once. Don't clear killroy on
            // that iteration — a change signalled during the collection round trip must
            // survive into the post-round recursive re-sync.
            val fromPrefetch = pendingPrefetch != null

            var recordsRead = 0
            val durationMs = measureTimedValue {
                try {
                    if (!fromPrefetch) killroy.value = false // Atomic
                    queryBatchResponse = pendingPrefetch
                        ?: query.queryBatch(driveId, request, ownerOdinId, skipUnreadable = true)
                    pendingPrefetch = null

                    if (queryBatchResponse.cursorState != null)
                        cursor = QueryBatchCursor.fromJson(queryBatchResponse.cursorState)
                    Logger.i("Received ${queryBatchResponse.searchResults.size} records from QueryBatch() on Drive $driveId")

                    val searchResults = queryBatchResponse.searchResults
                    if (searchResults.any { it.fileMetadata.appData.fileType == 7878 }) {
                        val chatGroupIds = searchResults
                            .filter { it.fileMetadata.appData.fileType == 7878 }
                            .mapNotNull { it.fileMetadata.appData.groupId }
                            .distinct()
                        Logger.d("DriveSync: batch contains ${chatGroupIds.size} chat conversation(s): $chatGroupIds")
                    }
                    // Gate: if previous batch's DB write failed, stop sync immediately
                    try {
                        pendingDbJob?.await()
                        pendingDbJob = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pendingDbJob = null
                        round.result = dbWriteFailed(e)
                        return
                    }

                    if (searchResults.isNotEmpty()) {
                        recordsRead = searchResults.size
                        totalCount += recordsRead
                        val batchCursorToSave = cursor
                        val batchTotalCount = totalCount  // captured for the async closure

                        pendingDbJob = scope.async {
                            val (_, upsertElapsed) = measureTimedValue {
                                fileHeaderProcessor.baseUpsertEntryZapZap(
                                    identityId = identityId,
                                    driveId = driveId,
                                    fileHeaders = searchResults,
                                    cursor = batchCursorToSave
                                )
                            }
                            Logger.i {
                                "DriveSync: batch upsert drive=$driveId rows=${searchResults.size} took=$upsertElapsed"
                            }
                            // DriveSync is a silent batched DB write — no per-batch
                            // BatchReceived (consumers reload from DriveMainIndex on
                            // Stopped(Completed); live per-file events come via
                            // DriveWebSocketUpsertWorker WS push). The one signal we
                            // DO emit per batch is a payload-free Progress event so
                            // DriveSyncManager can advance Synchronizing(count) for
                            // the login-screen progress UI.
                            eventBus.emit(
                                BackendEvent.DriveEvent.Progress(driveId, batchTotalCount)
                            )
                        }
                    }

                    if (!queryBatchResponse.hasMoreRows)
                        break
                    retryCount = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ForbiddenException) {
                    Logger.w("DriveSync: drive $driveId returned 403 Forbidden — unmounting for this session")
                    killroy.value = false
                    round.result = BackendEvent.DriveResult.PermissionDenied
                    break
                } catch (e: Exception) {
                    // Only a connection cut mid-read is worth retrying at once; an offline device fails now.
                    val isTransientNetworkError = e.causes().any {
                        it::class.simpleName == "SocketException" ||
                            it.message?.contains("Software caused connection abort") == true ||
                            it.message?.contains("Connection reset") == true
                    }
                    if (isTransientNetworkError && retryCount < maxRetries) {
                        retryCount++
                        Logger.w("Network abort on drive $driveId, retrying (attempt $retryCount/$maxRetries): ${e.message}")
                        delay(1000L * retryCount)
                        continue
                    }
                    val cursorInfo = if (cursor != null) "mid-sync" else "fresh sync (cursor=null)"
                    val reason = if (isTransientNetworkError)
                        "Network error after $maxRetries retries: ${e.message}"
                    else
                        "Non-transient error (${e::class.simpleName}): ${e.message}"
                    Logger.e("Drive $driveId sync failed ($cursorInfo): $reason")
                    round.result = BackendEvent.DriveResult.Aborted("Sync failed: $reason", FailureKind.of(e))
                    break
                }
            }

            // A prefetched page has ~0ms duration — adapting on it would spuriously double batchSize.
            if (recordsRead > 0 && !fromPrefetch) {
                val batchWas = batchSize
                if (durationMs.duration.inWholeMilliseconds > 2000)
                    batchSize = ((batchSize * 3) / 4).coerceIn(50, 1000)
                else
                    batchSize = (batchSize * 2).coerceIn(50, 1000)

                Logger.d("Batch size: $batchWas, took ${durationMs.duration.inWholeMilliseconds}ms, now adjusted to: $batchSize")
            }
        }

    }

    /**
     * Runs each of [queries] to completion (full pagination), upserting results with
     * `cursor = null` so the drive's persisted CursorStorage position is never
     * touched. Adds to [Round.totalCount] so the crawl's Progress counts
     * continue from here. Uses the same OldestFirst / AnyChangeDate ordering as the
     * main crawl, paginating with a LOCAL cursor that's never saved.
     *
     * Best-effort: a query failure is logged and answers false, and we fall through
     * to the crawl rather than aborting the whole round — a conversation-list hiccup
     * must not block message sync. Running them again is harmless (idempotent upserts).
     */
    private suspend fun runWholeQueries(
        query: DriveQueryProvider,
        queries: List<FileQueryParams>,
        round: Round,
        clearKillroy: Boolean,
    ): Boolean {
        if (queries.isEmpty()) return true

        for (queryParams in queries) {
            var initialCursor: QueryBatchCursor? = null
            while (true) {
                val request = QueryBatchRequest(
                    queryParams = queryParams,
                    resultOptionsRequest = QueryBatchResultOptionsRequest(
                        maxRecords = batchSize,
                        includeMetadataHeader = true,
                        cursorState = initialCursor?.toJson(),
                        includeTransferHistory = true,
                        ordering = QueryBatchSortOrder.OldestFirst,
                        sorting = QueryBatchSortField.AnyChangeDate
                    )
                )

                val response = try {
                    if (clearKillroy) killroy.value = false // Atomic
                    query.queryBatch(driveId, request, ownerOdinId, skipUnreadable = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("DriveSync: whole query on $driveId failed, continuing to the crawl: ${e.message}")
                    return false
                }

                if (response.cursorState != null)
                    initialCursor = QueryBatchCursor.fromJson(response.cursorState)

                val results = response.searchResults
                if (results.isNotEmpty()) {
                    // cursor = null: do NOT clobber the windowed drive cursor —
                    // performBaseUpsert persists any non-null cursor to CursorStorage.
                    try {
                        fileHeaderProcessor.baseUpsertEntryZapZap(
                            identityId = identityId,
                            driveId = driveId,
                            fileHeaders = results,
                            cursor = null
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw LocalWriteFailed(e)
                    }
                    round.totalCount += results.size
                    eventBus.emit(BackendEvent.DriveEvent.Progress(driveId, round.totalCount))
                }

                if (!response.hasMoreRows) break
            }
        }
        Logger.i("DriveSync: whole queries done on $driveId, ${round.totalCount} records")
        return true
    }

    private var caughtUp = false

    private suspend fun isCaughtUp(catchUp: DriveSyncPolicy.CatchUp): Boolean {
        if (!caughtUp) caughtUp = databaseManager.keyValue.selectByKey(catchUp.doneKey) != null
        return caughtUp
    }

    private suspend fun markCaughtUp(catchUp: DriveSyncPolicy.CatchUp) {
        databaseManager.keyValue.upsertValue(catchUp.doneKey, byteArrayOf(1))
        caughtUp = true
    }
}
