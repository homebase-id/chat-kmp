package id.homebase.api.sync.database

import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.client.NetworkException
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.platform.BackgroundExecutionAssertion
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.client.drives.upload.StagedPayloadMissingException

/** An outbox over an in-memory database; the explicit dispatcher is what lets the database run in tests. */
internal fun runOutboxSyncTest(body: suspend TestScope.(DatabaseManager, OutboxSync) -> Unit) = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val db = DatabaseManager({ createInMemoryDatabase() }, dispatcher = dispatcher, readDispatcher = dispatcher)
    try {
        body(db, OutboxSync(db, TestUploader(), EventBus(), backgroundScope))
    } finally {
        db.close()
    }
}

class TestUploader : OutboxUploader {
    var shouldFail = false
    var failureException: Throwable? = null

    // `uploaded` is appended to from up to MAX_SENDING_THREADS=3 concurrent send
    // coroutines inside OutboxSync. On Kotlin/Native a plain `mutableListOf` racing
    // `add()` from multiple coroutines can surface as ConcurrentModificationException
    // with `at null:-1` (JVM's ArrayList silently corrupts but doesn't fail-fast on
    // add). Keep the list as immutable snapshots inside an atomicfu reference; readers
    // get a stable List<Outbox> view per access.
    private val _uploaded = atomic<List<Outbox>>(emptyList())
    val uploaded: List<Outbox> get() = _uploaded.value

    // For concurrency testing
    private val currentActive = atomic(0)
    var maxActive = 0

    override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
        Logger.i("Uploading item")

        val current = currentActive.incrementAndGet()
        maxActive = maxOf(maxActive, current)

        eventBus.emit(
            BackendEvent.OutboxEvent.ItemProgress(
                outboxRecord.driveId, outboxRecord.uniqueId, 0.5F
            )
        )

        failureException?.let {
            currentActive.decrementAndGet()
            throw it
        }

        if (shouldFail) {
            currentActive.decrementAndGet()
            throw Exception("Test failure")
        }

        // Virtual delay to simulate upload time (critical for concurrency observation)
        kotlinx.coroutines.delay(1000)

        _uploaded.update { it + outboxRecord }
        currentActive.decrementAndGet()
    }
}

private fun clientException(
    status: Int = 400,
    errorCode: OdinClientErrorCode = OdinClientErrorCode.UnhandledScenario,
    message: String,
): ClientException = ClientException(
    status = status,
    errorCode = errorCode,
    message = message,
    correlationId = null,
    problem = ProblemDetails(status = status, title = message),
)


/**
 * iOS-sim teardown race (root cause). OutboxSync's worker coroutines run on
 * `backgroundScope` (virtual time), but every DB call hops to a *real* dispatcher
 * via `OutboxWrapper` → `DatabaseManager.withWriteValue`/`readValue`
 * (`Dispatchers.Default.limitedParallelism(1)` for writes, `Dispatchers.IO` for
 * reads). `advanceUntilIdle()` only drains the *virtual* scheduler, so a coroutine
 * parked inside `withContext(realDispatcher)` looks idle and the test body proceeds
 * while real-thread DB work is still in flight. When the `runTest` block then
 * returned and `db.close()` ran, that late work raced `NativeSqliteDriver`'s
 * connection-pool teardown and surfaced as `ConcurrentModificationException at
 * null:-1` (occasionally a segfault). JVM never reproduced it — `JdbcSqliteDriver`
 * is single-connection and serializes implicitly.
 *
 * Fix (option 1): [runOutboxTest] binds the DatabaseManager's read+write
 * dispatchers to runTest's virtual-time `testScheduler`. Now `advanceUntilIdle()`
 * genuinely drains all DB work, so the outbox is quiescent before `db.close()` —
 * no real-thread work outlives the test on any target. The helper also owns the
 * `db.close()` in a `finally`.
 *
 * Two tests can't use the helper because their semantics depend on the real/virtual
 * time split (each constructs its own real-dispatcher DatabaseManager and says why):
 * `testFailureAndRetry` and `testTryEnqueueDoesNotBlockOnSaturatedEventBus`.
 */
class OutboxSyncTest {

    /**
     * Runs an outbox test with the DatabaseManager's read+write dispatchers bound to
     * runTest's virtual-time [TestScope.testScheduler] instead of the production
     * real-thread dispatchers. See the class KDoc for why this closes the iOS-sim
     * `ConcurrentModificationException at null:-1` teardown race. The DatabaseManager
     * is created inside `runTest` (so it can see `testScheduler`) and closed in a
     * `finally`.
     */
    private fun runOutboxTest(body: suspend TestScope.(db: DatabaseManager) -> Unit) = runTest {
        val dbDispatcher = StandardTestDispatcher(testScheduler)
        val db = DatabaseManager(
            { createInMemoryDatabase() },
            dispatcher = dbDispatcher,
            readDispatcher = dbDispatcher,
        )
        try {
            body(db)
        } finally {
            db.close()
        }
    }


    @Test
    fun reapIdleOutboxTemps_deletesOldOrphansOnlyWhenIdle() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(
            databaseManager = db, uploader = TestUploader(), eventBus = EventBus(), scope = backgroundScope, fileSystem = fs,
        )
        val dir = "/cache/outbox-temp".toPath()
        fs.createDirectories(dir)
        fun write(name: String): Long {
            val p = dir / name
            fs.write(p) { writeUtf8("x") }
            return fs.metadata(p).lastModifiedAtMillis!!
        }

        // Idle + OLDER than maxAge → reaped (a real crash-orphan).
        val m1 = write("enc_old.encrypted")
        sync.reapIdleOutboxTemps(dir.toString(), maxAgeMs = 1_000, nowMs = m1 + 5_000)
        assertFalse(fs.exists(dir / "enc_old.encrypted"), "idle + old orphan must be reaped")

        // Idle + YOUNGER than maxAge → kept (the create-race guard: a just-written temp is safe).
        val m2 = write("enc_new.encrypted")
        sync.reapIdleOutboxTemps(dir.toString(), maxAgeMs = 1_000, nowMs = m2 + 500)
        assertTrue(fs.exists(dir / "enc_new.encrypted"), "a just-written temp must never be reaped")

        // Staged HLS payloads are whole hls_<uuid>/ DIRECTORIES (#842): idle + old → reaped
        // recursively (a flat delete() would fail on the non-empty dir and leak it forever).
        val hlsDir = dir / "hls_orphan"
        fs.createDirectories(hlsDir)
        fs.write(hlsDir / "index.ts") { writeUtf8("segments") }
        fs.write(hlsDir / "index.m3u8") { writeUtf8("playlist") }
        val hlsMtime = fs.metadata(hlsDir).lastModifiedAtMillis!!
        sync.reapIdleOutboxTemps(dir.toString(), maxAgeMs = 1_000, nowMs = hlsMtime + 5_000)
        assertFalse(fs.exists(hlsDir), "idle + old orphan hls_ dir must be reaped recursively")

        // A directory that is NOT hls_-shaped is unexpected here → never touched.
        val strangeDir = dir / "not-ours"
        fs.createDirectories(strangeDir)
        fs.write(strangeDir / "file.bin") { writeUtf8("x") }
        val strangeMtime = fs.metadata(strangeDir).lastModifiedAtMillis!!
        sync.reapIdleOutboxTemps(dir.toString(), maxAgeMs = 1_000, nowMs = strangeMtime + 5_000)
        assertTrue(fs.exists(strangeDir / "file.bin"), "non-hls directories must never be reaped")

        // NON-EMPTY outbox + old file → kept (a pending/offline row might reference it).
        sync.tryEnqueue(DeleteFilesByGroupIdOutboxRequest(driveId = Uuid.random(), groupIds = listOf(Uuid.random())))
        val m3 = write("enc_pending.encrypted")
        val hlsPending = dir / "hls_pending"
        fs.createDirectories(hlsPending)
        fs.write(hlsPending / "index.ts") { writeUtf8("segments") }
        sync.reapIdleOutboxTemps(dir.toString(), maxAgeMs = 1_000, nowMs = m3 + 5_000)
        assertTrue(fs.exists(dir / "enc_pending.encrypted"), "must not reap while the outbox is non-empty")
        assertTrue(fs.exists(hlsPending / "index.ts"), "must not reap hls dirs while the outbox is non-empty")
    }

    @Test
    fun aKeyHeaderTransformRowIsSentWithoutAnyPerItemEvent() = runOutboxTest { db ->
        val eventBus = EventBus()
        val sync = OutboxSync(databaseManager = db, uploader = TestUploader(), eventBus = eventBus, scope = backgroundScope)
        sync.setOnline(true)
        val seen = mutableListOf<BackendEvent>()
        val collecting = launch { eventBus.events.collect { seen += it } }
        val completed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first().totalCount }
        testScheduler.runCurrent()

        sync.tryEnqueue(Uuid.random(), Uuid.random(), priority = 500, uploadType = DriveOutboxUploader.TransformKeyHeaders, json = "{}")
        assertTrue(sync.send())
        advanceUntilIdle()

        assertEquals(1, completed.await())
        collecting.cancel()
        val perItem = seen.filter {
            it is BackendEvent.OutboxEvent.ItemEnqueued || it is BackendEvent.OutboxEvent.ItemStarted ||
                it is BackendEvent.OutboxEvent.ItemCompleted || it is BackendEvent.OutboxEvent.ItemFailed ||
                it is BackendEvent.OutboxEvent.OutboxItemDropped
        }
        assertEquals(emptyList(), perItem)
    }

    @Test
    fun testSuccessfulSend() = runOutboxTest { db ->
        val eventBus = EventBus()  // Fresh instance per test

        // We cannot use "use" in these tests since it'll mess up waiting for threads
        val uploader = TestUploader()

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        // This will count total number of items sent via the events.
        // It's necessary to ensure all threads are finished.
        // This must be setup in the beginning of the test before we send()
        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>()
                .first().totalCount
        }
        // Kick off the async collector before we send
        testScheduler.runCurrent()

        // Insert a record
        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null
        )

        // Trigger send
        val started = sync.send()
        assertTrue(started, "Should start sending")

        // Advance time to let coroutines complete
        advanceUntilIdle()

        // Wait for the final events too
        val completedCount = completedDeferred.await()

        // Assertions
        assertEquals(1, completedCount)
        assertEquals(1, uploader.uploaded.size)
        assertEquals(driveId, uploader.uploaded[0].driveId)
        assertEquals(uniqueId, uploader.uploaded[0].uniqueId)
        // Check that item was deleted
        assertEquals(0L, db.outbox.count())
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    @Test
    fun testFailureAndRetry() {
        // NOT runOutboxTest (see class KDoc): this test must freeze after exactly one
        // failed attempt. With the DB on virtual time, advanceUntilIdle() would drain
        // the entire 20-step backoff schedule and the row would be dropped (count==0)
        // instead of re-queued (count==1). Keep the production real-thread dispatchers
        // so the retry's scheduled delay parks instead of being advanced through.
        val db = DatabaseManager({ createInMemoryDatabase() })

        runTest {
            val eventBus = EventBus()  // Fresh instance per test

            val uploader = TestUploader()
            uploader.shouldFail = true

            val sync = OutboxSync(
                databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
            )
            sync.setOnline(true)

            val completedDeferred = async {
                eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>()
                    .first().totalCount
            }
            testScheduler.runCurrent() // Kick off the async collector

            // Insert a record
            val driveId = Uuid.random()
            val fileId = Uuid.random()
            db.outbox.insert(
                driveId = driveId,
                uniqueId = fileId,
                dependencyUniqueId = null,
                priority = 0,
                uploadType = 0,
                json = byteArrayOf(),
                filePaths = null
            )

            try {
                sync.send()
            } catch (e: Exception) {
                // It's meant to fail, snatch the exception without an error in the log
            }
            advanceUntilIdle()

            // Wait for the final events too
            val completedCount = completedDeferred.await()

            assertEquals(0, completedCount)
            // Item should not be deleted, count should still be 1
            assertEquals(1L, db.outbox.count())
            // Check that uploader was called but failed (not added to uploaded)
            assertEquals(0, uploader.uploaded.size)
            sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
        }
        db.closeIgnoringTeardownRace()  // real-dispatcher teardown race; see helper
    }

    @Test
    fun testConcurrencyLimit() = runOutboxTest { db ->
        val eventBus = EventBus()  // Fresh instance per test

        val uploader = TestUploader()

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>()
                .first().totalCount
        }
        testScheduler.runCurrent() // Kick off the async collector

        // Insert 5 records
        val records = (1..5).map {
            val driveId = Uuid.random()
            val fileId = Uuid.random()
            db.outbox.insert(
                driveId = driveId,
                uniqueId = fileId,
                dependencyUniqueId = null,
                priority = 0,
                uploadType = 0,
                json = byteArrayOf(),
                filePaths = null
            )
            Pair(driveId, fileId)
        }

        // Start sending - should spawn up to 3 threads
        val started1 = sync.send()
        assertTrue(started1)

        advanceUntilIdle()

        // Wait for the final events too
        val completedCount = completedDeferred.await()

        // Assertions
        assertEquals(5, completedCount)
        assertTrue(uploader.maxActive <= 3)

        // Should have processed 3 items initially (since semaphore allows 3)
        assertEquals(records.size, uploader.uploaded.size)
        // 0 items should remain
        assertEquals(0L, db.outbox.count())
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    @Test
    fun testMaxRetriesDrop() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.shouldFail = true

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        // Insert a record and pre-set checkOutCount to 19 (one attempt away from the limit of 20)
        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null
        )
        db.driver.execute(null, "UPDATE Outbox SET checkOutCount = 19", 0)

        assertEquals(1L, db.outbox.count())

        try {
            sync.send()
        } catch (_: Exception) {
        }
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        // Item should be dropped — removed from outbox
        assertEquals(0L, db.outbox.count())
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(driveId, dropped.driveId)
        assertEquals(20, dropped.attempts)
        assertEquals("retries exhausted (20)", dropped.reason)
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression: pressing Send on partial connectivity must not hang.
     *
     * Bug (homebase.log 2026-04-17 15:14:56): text-message send suspended between the
     * "encrypting" and "outbox enqueued" log lines. The only suspending step in between
     * is `OutboxSync.tryEnqueue`'s `eventBus.emit(ItemEnqueued)`. On partial connectivity
     * other EventBus subscribers (AuthConnectionCoordinator, ConnectionRequestService,
     * DriveContactService) do slow network IO synchronously inside `collect { … }`; the
     * 11-slot SharedFlow buffer fills up, and the default SUSPEND overflow parks every
     * subsequent emit — including the one from tryEnqueue — so the Send coroutine never
     * returns and the UI's Send button stays disabled.
     *
     * Contract under test: tryEnqueue must complete within a bounded time regardless of
     * whether the bus is saturated. The outbox is the durable queue; notifying listeners
     * is a best-effort side-effect that must not gate enqueue completion.
     */
    @Test
    fun testTryEnqueueDoesNotBlockOnSaturatedEventBus() {
        // NOT runOutboxTest (see class KDoc): this test deliberately blocks the test
        // thread on `withContext(Dispatchers.Default)` with a REAL withTimeout, and
        // needs the inner DB insert to make progress on a real dispatcher while the
        // virtual scheduler is parked. Binding the DB to virtual time would deadlock it.
        val db = DatabaseManager({ createInMemoryDatabase() })

        runTest {
            val eventBus = EventBus()
            val uploader = TestUploader()

            val sync = OutboxSync(
                databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
            )

            // Simulate a subscriber that blocks inside `collect { … }` the way the real
            // ConnectionRequestService / AuthConnectionCoordinator / DriveContactService
            // subscribers do when they call a suspending network fetch on partial
            // connectivity: the first event is picked up, the collect body never returns,
            // and further emissions pile up in the 65-slot buffer (replay 1 + extraBufferCapacity 64).
            val blocker = CompletableDeferred<Unit>()
            val collectorJob = backgroundScope.launch {
                eventBus.events.collect {
                    blocker.await()
                }
            }
            testScheduler.runCurrent()

            // Saturate the bus buffer. We launch each emit so emits that can't fit don't
            // suspend the test body itself — they stay parked inside their own launched
            // coroutine, leaving the bus in a "next emit will suspend" state. The count must
            // exceed the 65-slot buffer with margin; the overflow emits simply park harmlessly.
            repeat(128) { i ->
                backgroundScope.launch {
                    eventBus.emit(BackendEvent.OutboxEvent.Failed("saturate-$i"))
                }
            }
            testScheduler.runCurrent()

            // Now exercise the enqueue path. On `main` the `eventBus.emit(ItemEnqueued)`
            // inside tryEnqueue will park behind the full buffer → withTimeout fires →
            // test fails with TimeoutCancellationException. After the fix (tryEmit /
            // fire-and-forget) tryEnqueue completes promptly.
            //
            // We use a REAL-time timeout (withContext(Dispatchers.Default)) because the
            // inner DB insert hops to Dispatchers.Default.limitedParallelism(1) and
            // runTest's virtual-time auto-advance can fire the deadline before the real
            // DB work returns, which would create a false positive on the fix branch.
            val driveId = Uuid.random()
            val uniqueId = Uuid.random()
            val enqueued = withContext(Dispatchers.Default) {
                withTimeout(3.seconds) {
                    sync.tryEnqueue(
                        driveId = driveId,
                        uniqueId = uniqueId,
                        dependencyUniqueId = null,
                        priority = 1,
                        uploadType = 0,
                        json = ""
                    )
                }
            }

            assertTrue(enqueued.enqueued, "tryEnqueue should report success")
            assertEquals(1L, db.outbox.count(), "record should be durably inserted in outbox")

            // Clean up — release the blocked collector so backgroundScope can finish.
            blocker.complete(Unit)
            collectorJob.cancel()
            sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
        }
        db.closeIgnoringTeardownRace()  // real-dispatcher teardown race; see helper
    }

    /**
     * Regression: re-enqueueing a request for the same `(driveId, uniqueId)` while a stale
     * row is still retrying used to crash the edit-message flow.
     *
     * Bug (homebase.log 2026-04-18 12:09:51): after the server returned 400 on `UpdateFile(2)`,
     * the outbox kept the row for retry. A second `tryEnqueue` for the same message then hit
     * `SQLiteException: [SQLITE_CONSTRAINT_UNIQUE] A UNIQUE constraint failed (UNIQUE constraint
     * failed: Outbox.driveId, Outbox.uniqueId)` — because the INSERT statement is a plain insert,
     * not an upsert. The exception was caught, `tryEnqueue` returned false, and
     * `ChatMessageSenderService.updateMessage` re-threw as `IllegalStateException: Failed to
     * update chat message`, which surfaced as a user-visible toast on every retry attempt.
     *
     * Contract under test: `tryEnqueue` on a duplicate `(driveId, uniqueId)` reports
     * [EnqueueResult.AlreadyQueued] (doesn't throw) and leaves the original row untouched —
     * distinguishable from a real DB failure ([EnqueueResult.Failed]). Callers that want the
     * new request to supersede the old one must use `replaceEnqueue`.
     */
    @Test
    fun testTryEnqueueDuplicateReturnsAlreadyQueuedAndKeepsOriginal() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()

        val first = sync.tryEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = 2, // UpdateFile
            json = "original"
        )
        assertEquals(EnqueueResult.Enqueued, first, "first enqueue should succeed")
        assertTrue(first.enqueued)
        assertEquals(1L, db.outbox.count())

        val second = sync.tryEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = 2,
            json = "superseding"
        )
        assertEquals(
            EnqueueResult.AlreadyQueued, second,
            "duplicate tryEnqueue must report AlreadyQueued — not throw, and not a generic failure"
        )
        assertFalse(second.enqueued)
        assertEquals(1L, db.outbox.count(), "original row must remain")

        val row = db.outbox.checkout()
        assertNotNull(row)
        assertEquals("original", row.json.decodeToString(), "original row's payload must be preserved")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * The strand guard in `replaceEnqueue` (see `wouldStrandPendingCreate`) must be
     * distinguishable from a DB failure: replacing a pending UploadNewFile with an
     * UpdateFile is refused with [EnqueueResult.WouldStrandCreate] and the queued
     * create stays untouched.
     */
    @Test
    fun testReplaceEnqueueRefusesToStrandPendingCreate() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()

        val create = sync.tryEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = DriveOutboxUploader.UploadNewFile,
            json = "create"
        )
        assertTrue(create.enqueued)

        val result = sync.replaceEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = DriveOutboxUploader.UpdateFile,
            json = "edit"
        )
        assertEquals(EnqueueResult.WouldStrandCreate, result)
        assertEquals(1L, db.outbox.count(), "the pending create must remain")

        val row = db.outbox.checkout()
        assertNotNull(row)
        assertEquals("create", row.json.decodeToString(), "the un-sent create must not be replaced")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    @Test
    fun testReplaceEnqueueKeepsAPendingDeleteOverPeerAgainstAChange() = runOutboxTest { db ->
        val sync = OutboxSync(databaseManager = db, uploader = TestUploader(), eventBus = EventBus(), scope = backgroundScope)
        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        sync.replaceEnqueue(driveId, uniqueId, null, 1, DriveOutboxUploader.DeleteFileOverPeer, "delete")

        val result = sync.replaceEnqueue(driveId, uniqueId, null, 1, DriveOutboxUploader.UpdateFileOverPeer, "edit")

        assertEquals(EnqueueResult.AlreadyQueued, result)
        assertEquals("delete", db.outbox.checkout()!!.json.decodeToString(), "a change after a delete would undo it")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression for the fix of the above: when the caller *wants* the new request to supersede
     * the stale one (as `ChatMessageSenderService.updateMessage` does for every edit), using
     * `replaceEnqueue` must not throw, must leave exactly one row, and must replace the payload.
     */
    @Test
    fun testReplaceEnqueueSupersedesExistingRow() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()

        val first = sync.tryEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = 2,
            json = "stale"
        )
        assertTrue(first.enqueued)

        val replaced = sync.replaceEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 1,
            uploadType = 2,
            json = "fresh"
        )
        assertEquals(EnqueueResult.Enqueued, replaced, "replaceEnqueue must succeed even when a row already exists")
        assertEquals(1L, db.outbox.count(), "exactly one row should remain after replace")

        val row = db.outbox.checkout()
        assertNotNull(row)
        assertEquals("fresh", row.json.decodeToString(), "new payload must win over the stale one")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression: a `NotFoundException` from the uploader (e.g. local file no longer
     * present when DriveOutboxUploader.updateLocalMetadataContent goes to look it up)
     * is a permanent failure — must drop on the first attempt instead of burning
     * 20 retries (~48h).
     */
    @Test
    fun testPermanentFailure_NotFoundExceptionDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = NotFoundException()

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        assertEquals(0L, db.outbox.count(), "row must be dropped on first attempt")
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(driveId, dropped.driveId)
        assertEquals(1, dropped.attempts, "drop must happen on attempt 1, not after MAX_RETRIES")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * #842: a staged payload file missing at drain time (DriveUploadProvider's
     * pre-flight throws [StagedPayloadMissingException]) is permanent — the
     * source bytes are gone, no retry can bring them back. Pre-#842 this
     * surfaced as a platform IO error wrapped into a transient "Network
     * failure" and burned 20 retries (~48h) with the message stuck.
     */
    @Test
    fun testPermanentFailure_StagedPayloadMissingDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = StagedPayloadMissingException(
            path = "/data/outbox-staging/enc123.encrypted",
            payloadKey = "chat_img",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        assertEquals(0L, db.outbox.count(), "row must be dropped on first attempt")
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(1, dropped.attempts, "drop must happen on attempt 1, not after MAX_RETRIES")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression: a `ClientException` carrying `errorCode = VersionTagMismatch`
     * (the structured server response) is permanent — drop on first attempt.
     * This locks in the existing enum-based branch in `isPermanentFailure`.
     */
    @Test
    fun testPermanentFailure_VersionTagMismatchByCodeDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.VersionTagMismatch,
            message = "Mismatching version tag 7373d519-d042-d100-4aad-a8e5d48dd851",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        assertEquals(0L, db.outbox.count())
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(1, dropped.attempts)
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression for the actual user-reported scenario (homebase.log 2026-05-04):
     * the server collapsed `errorCode` to `UnhandledScenario` while preserving the
     * title `Mismatching version tag …`. Without a title-match fallback this loops
     * for 20 retries / ~48h. The fallback in `classifyPermanentFailure` must drop
     * on attempt 1 — and the drop must be honest: no `ItemCompleted` for an
     * update the server rejected (previously `DriveOutboxUploader.upload`
     * swallowed this case by returning normally, faking a successful send).
     */
    @Test
    fun testPermanentFailure_MismatchingVersionTagByTitleDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.UnhandledScenario,
            message = "Mismatching version tag 7373d519-d042-d100-4aad-a8e5d48dd851",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        // Collect ALL outbox events so we can assert what was NOT emitted; await
        // the terminal `Completed` before asserting (see class KDoc — a bare
        // advanceUntilIdle() can return before the worker drains).
        val events = mutableListOf<BackendEvent.OutboxEvent>()
        val collectorJob = backgroundScope.launch {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent>().collect { events.add(it) }
        }
        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        completedDeferred.await()
        advanceUntilIdle() // let the list collector drain anything still buffered

        val dropped = events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().single()

        assertEquals(0L, db.outbox.count())
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(1, dropped.attempts)
        assertTrue(
            events.filterIsInstance<BackendEvent.OutboxEvent.ItemCompleted>().isEmpty(),
            "a dropped item must NOT be reported as completed",
        )

        collectorJob.cancel()
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Honest-drop contract for the self-recipient rejection: "Cannot transfer
     * to yourself" is a terminal 400 (the recipient list contains the
     * logged-in identity; the server rejects it forever).
     *
     * Previously this case was swallowed inside `DriveOutboxUploader.upload`
     * by returning normally — OutboxSync then took the success path and
     * emitted `ItemCompleted`, so the chat bubble showed *sent* for a message
     * that never reached the server. The classification now lives in
     * `classifyPermanentFailure` and the drop must be honest: row deleted on
     * attempt 1, `OutboxItemDropped` emitted, NO `ItemCompleted`, and the
     * final `Completed` batch event counts 0 sent items.
     */
    @Test
    fun testPermanentFailure_CannotTransferToYourselfDropsHonestly() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.UnhandledScenario,
            message = "Cannot transfer to yourself: frodo.dotyou.cloud",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        // Collect ALL outbox events so we can assert what was NOT emitted.
        // `advanceUntilIdle()` alone is not enough to drain the worker (see the
        // class KDoc) — the established pattern in this file is to await the
        // terminal `Completed` event (emitted when the last worker exits)
        // before asserting.
        val events = mutableListOf<BackendEvent.OutboxEvent>()
        val collectorJob = backgroundScope.launch {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent>().collect { events.add(it) }
        }
        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val completed = completedDeferred.await()
        advanceUntilIdle() // let the list collector drain anything still buffered

        assertEquals(0L, db.outbox.count(), "row must be dropped on first attempt")

        val dropped = events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().single()
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(driveId, dropped.driveId)
        assertEquals(1, dropped.attempts, "drop must happen on attempt 1, not after MAX_RETRIES")
        assertNotNull(dropped.reason, "a permanent drop must carry its classifier reason")
        assertTrue(
            dropped.reason.contains("Cannot transfer to yourself"),
            "reason should surface the server message; was: ${dropped.reason}",
        )

        assertTrue(
            events.filterIsInstance<BackendEvent.OutboxEvent.ItemCompleted>().isEmpty(),
            "a dropped item must NOT be reported as completed — that's the fake-success bug",
        )
        assertEquals(0, completed.totalCount, "nothing was sent, so the batch count must be 0")

        collectorJob.cancel()
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression for the URL-preview SVG bug (homebase.log 2026-05-17 17:34:21):
     * `getLinkPreview` returned an inline SVG `data:` URI for Google Calendar.
     * `ThumbnailGenerator` wrapped the SVG bytes (1634 raw) verbatim in an
     * EmbeddedThumb, the server rejected the upload with HTTP 400
     * "Thumbnail size of 1634 exceeds 1024" (errorCode collapsed to
     * UnhandledScenario), and the outbox treated it as retryable — the
     * stuck row blocked every subsequent message in the conversation for
     * ~48h via dependency-id chaining. After the fix, the size-exceeds
     * pattern in `isPermanentFailure` drops the row on attempt 1.
     */
    @Test
    fun testPermanentFailure_ThumbnailSizeExceedsDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.UnhandledScenario,
            message = "Thumbnail size of 1634 exceeds 1024",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        assertEquals(0L, db.outbox.count(), "row must be dropped on first attempt")
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(1, dropped.attempts, "drop must happen on attempt 1, not after MAX_RETRIES")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression for the web video-send "stuck on Done forever" scenario
     * (PR #640 follow-up): a conversation file whose UploadNewFile recovers via
     * `DriveOutboxUploader.retryAsUpdate` is rejected by the server with HTTP 400
     * "When updating an encrypted file, the AES key must match the existing key …"
     * (errorCode collapsed to UnhandledScenario). The outbox row carries a fixed
     * key, so every retry replays the same wrong key — deterministically
     * unrecoverable. Without the title-match in `isPermanentFailure` it loops for
     * 20 retries / ~48h and dependency-chains every message behind it. After the
     * fix it drops on attempt 1.
     */
    @Test
    fun testPermanentFailure_AesKeyMismatchDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.UnhandledScenario,
            message = "When updating an encrypted file, the AES key must match the existing key. " +
                    "Changing the AES key can invalidate existing encrypted payloads. " +
                    "If you need to rotate keys, re-upload the file instead.",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val droppedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first()
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()

        val dropped = droppedDeferred.await()

        assertEquals(0L, db.outbox.count(), "row must be dropped on first attempt")
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(driveId, dropped.driveId)
        assertEquals(1, dropped.attempts, "drop must happen on attempt 1, not after MAX_RETRIES")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Regression: once the head of a dependency chain is dropped (permanent
     * failure), the next message in the chain must become eligible to
     * checkout. This locks in the SQL behavior in `OutboxQueries.kt`
     * (`WHERE … dependencyUniqueId IS NULL OR EXISTS(dep row)`).
     */
    @Test
    fun testDependencyChainUnblocksAfterPermanentFailure() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        uploader.failureException = clientException(
            errorCode = OdinClientErrorCode.UnhandledScenario,
            message = "Thumbnail size of 1634 exceeds 1024",
        )

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>()
                .first().totalCount
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val stuckHead = Uuid.random()
        val dependent = Uuid.random()

        db.outbox.insert(
            driveId = driveId,
            uniqueId = stuckHead,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )
        db.outbox.insert(
            driveId = driveId,
            uniqueId = dependent,
            dependencyUniqueId = stuckHead,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )
        assertEquals(2L, db.outbox.count())

        // After head drops on attempt 1, the dependent becomes
        // eligible. Future uploader.upload() calls still throw the
        // size-exceeds exception → dependent also drops.
        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()
        completedDeferred.await()

        assertEquals(
            0L, db.outbox.count(),
            "both stuck head and its dependent must be drained — dependent " +
                    "stays in outbox only as long as the head exists"
        )
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * cancelPending contract: queued rows are removed and classified
     * (create vs other); a missing row reports NothingPending.
     */
    @Test
    fun testCancelPendingRemovesQueuedRowsAndClassifies() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )

        val driveId = Uuid.random()
        val createId = Uuid.random()
        val editId = Uuid.random()

        sync.tryEnqueue(
            driveId = driveId, uniqueId = createId, dependencyUniqueId = null,
            priority = 1, uploadType = DriveOutboxUploader.UploadNewFile, json = "create",
        )
        sync.tryEnqueue(
            driveId = driveId, uniqueId = editId, dependencyUniqueId = null,
            priority = 1, uploadType = DriveOutboxUploader.UpdateFile, json = "edit",
        )
        assertEquals(2L, db.outbox.count())

        assertEquals(CancelOutcome.CancelledCreate, sync.cancelPending(driveId, createId))
        assertEquals(CancelOutcome.Cancelled, sync.cancelPending(driveId, editId))
        assertEquals(0L, db.outbox.count(), "both queued rows must be removed")

        assertEquals(
            CancelOutcome.NothingPending, sync.cancelPending(driveId, createId),
            "a second cancel finds nothing",
        )
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * cancelPending must NOT delete a checked-out row: the worker already read
     * it, so deleting it can't stop the upload — it only fakes the cancel while
     * the request still ships (the old raw-deleteBy "ghost message" race).
     * The row must survive untouched and the caller gets InFlight(isCreate).
     */
    @Test
    fun testCancelPendingRefusesInFlightRow() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val uniqueId = Uuid.random()
        val file = fs.file("/cache/outbox-temp/uploading.enc")
        sync.tryEnqueue(upload(uniqueId, file.toString()), sendNow = false)
        // Simulate a worker holding the row.
        val checkedOut = db.outbox.checkout()
        assertNotNull(checkedOut)

        val outcome = sync.cancelPending(replaceDrive, uniqueId)
        assertEquals(CancelOutcome.InFlight(isCreate = true), outcome)
        advanceUntilIdle()
        runCurrent()

        val row = db.outbox.selectByDriveAndUnique(replaceDrive, uniqueId)
        assertNotNull(row, "in-flight row must survive a cancel attempt")
        assertNotNull(row.checkOutStamp, "row must remain checked out")
        assertTrue(fs.exists(file), "the upload in progress still reads its file")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /**
     * Cancelling the outbox scope mid-upload (logout, shutdown) must NOT be
     * recorded as a failed attempt: no `ItemFailed`/`Failed`/`OutboxItemDropped`
     * events, no `checkInFailed` (checkOutCount stays 0). The row stays checked
     * out and is recovered by the next start's `clearCheckedOut` — exactly like
     * an app kill. Locks in the CancellationException rethrow at the top of
     * `outboxSend`'s catch.
     */
    @Test
    fun testScopeCancellationMidUploadIsNotAFailedAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        // A dedicated, cancellable scope on the same virtual scheduler.
        val workerScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

        val uploadStarted = CompletableDeferred<Unit>()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                uploadStarted.complete(Unit)
                kotlinx.coroutines.delay(600_000) // parked until the scope is cancelled
                error("unreachable — upload should have been cancelled")
            }
        }

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = workerScope
        )
        sync.setOnline(true)

        val events = mutableListOf<BackendEvent.OutboxEvent>()
        val collectorJob = backgroundScope.launch {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent>().collect { events.add(it) }
        }
        testScheduler.runCurrent()

        val driveId = Uuid.random()
        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )

        sync.send()
        uploadStarted.await() // upload is now parked inside delay()

        workerScope.cancel()
        advanceUntilIdle()

        assertTrue(
            events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().isEmpty(),
            "cancellation must not be reported as an upload failure",
        )
        assertTrue(
            events.filterIsInstance<BackendEvent.OutboxEvent.Failed>().isEmpty(),
            "cancellation must not be reported as an upload failure",
        )
        assertTrue(
            events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().isEmpty(),
            "cancellation must never drop the row",
        )

        val row = db.outbox.selectByDriveAndUnique(driveId, uniqueId)
        assertNotNull(row, "row must survive cancellation")
        assertEquals(0L, row.checkOutCount, "cancellation must not count as a failed attempt")
        assertNotNull(
            row.checkOutStamp,
            "row stays checked out — the next start's clearCheckedOut recovers it",
        )

        collectorJob.cancel()
        // No sync.clearCheckout() here: the worker scope is dead, so activeThreads
        // never decremented — clearCheckout would just spin to its timeout.
    }

    @Test
    fun testEmptyOutbox() = runOutboxTest { db ->
        val eventBus = EventBus()  // Fresh instance per test

        val uploader = TestUploader()

        val sync = OutboxSync(
            databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>()
                .first().totalCount
        }
        testScheduler.runCurrent() // Kick off the async collector

        val started = sync.send()
        assertTrue(started)  // Starts thread but finds no work

        advanceUntilIdle()
        val completedCount = completedDeferred.await()

        assertEquals(0, completedCount)
        assertEquals(0, uploader.uploaded.size)
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    // ── send(force = true): the offline-bypass drain for background push wakes (#987) ──

    private suspend fun DatabaseManager.insertRow(
        driveId: Uuid = Uuid.random(),
        uniqueId: Uuid = Uuid.random(),
        priority: Long = 1,
    ): Pair<Uuid, Uuid> {
        outbox.insert(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = priority,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null
        )
        return driveId to uniqueId
    }

    @Test
    fun forcedSend_drainsWhileOffline() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)
        // Deliberately NEVER setOnline(true) — a background push wake has no websocket.

        val itemCompleted = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemCompleted>().first()
        }
        testScheduler.runCurrent()

        val (driveId, uniqueId) = db.insertRow()

        assertFalse(sync.send(), "plain send() must still decline offline")
        assertTrue(sync.send(force = true), "forced send must spawn a worker despite offline")

        // Await-then-assert (testSuccessfulSend pattern): the await suspends the test
        // coroutine, letting runTest drive the worker to completion.
        val ev = itemCompleted.await()
        assertEquals(driveId, ev.driveId)
        assertEquals(uniqueId, ev.uniqueId)
        assertEquals(1, uploader.uploaded.size, "the row must upload during the forced drain")
        assertEquals(0L, db.outbox.count(), "the sent row must be deleted")
        sync.clearCheckout(timeoutMs = 5_000)
    }

    @Test
    fun forcedSend_doesNotFlipOnlineState() = runOutboxTest { db ->
        val eventBus = EventBus()
        val sync = OutboxSync(databaseManager = db, uploader = TestUploader(), eventBus = eventBus, scope = backgroundScope)
        val completed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()
        db.insertRow()

        assertTrue(sync.send(force = true))
        completed.await() // forced drain finished

        assertFalse(sync.isCurrentlyOnline(), "force must not touch isOnline — the WS coordinator owns it")
        assertFalse(sync.send(), "a later plain send() must still decline offline")
        sync.clearCheckout(timeoutMs = 5_000)
    }

    @Test
    fun forcedSendFailure_backsOffAndDoesNotSelfRetryOffline() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader().apply { shouldFail = true }
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)

        val itemFailed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().first()
        }
        testScheduler.runCurrent()

        db.insertRow()
        assertTrue(sync.send(force = true))

        itemFailed.await()
        assertEquals(1L, db.outbox.count(), "failed row stays queued with backoff")
        // The post-backoff re-kick calls plain send(), which declines offline — the bypass
        // must never outlive the wake (verified by the send() gate; the row above proves no
        // successful retry happened).
        assertEquals(0, uploader.uploaded.size, "no upload may succeed while offline + failing")
        sync.clearCheckout(timeoutMs = 5_000)
    }

    @Test
    fun stalledUpload_isChargedAndBacksOffWithoutHoldingUpTheRest() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader().apply {
            failureException = id.homebase.api.client.UploadStalledException(90.seconds, bytesSent = 1_500_000, totalBytes = 36_758_080)
        }
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)

        val failures = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().take(2).toList()
        }
        testScheduler.runCurrent()

        val (driveA, uidA) = db.insertRow(priority = 0)
        val (driveB, uidB) = db.insertRow(priority = 1)

        assertTrue(sync.send(force = true))
        // ItemFailed is what takes the bubble off its frozen percentage.
        assertEquals(setOf(uidA, uidB), failures.await().map { it.uniqueId }.toSet())
        sync.clearCheckout(timeoutMs = 5_000)

        val rowA = db.outbox.selectByDriveAndUnique(driveA, uidA)
        val rowB = db.outbox.selectByDriveAndUnique(driveB, uidB)
        assertNotNull(rowA); assertNotNull(rowB)
        assertEquals(1L, rowA.checkOutCount, "a stall is a charged attempt")
        assertTrue(rowA.nextRunTime > 0, "and is retried after a backoff")
        assertEquals(1L, rowB.checkOutCount, "the pass went on to the next row")
    }

    @Test
    fun connectivityFailure_circuitBreaksPassAndDoesNotChargeAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader().apply {
            // Transport-level failure (no HTTP response) — what airplane mode produces.
            failureException = id.homebase.api.client.NetworkException(kotlinx.io.IOException("no route"))
        }
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)

        val itemFailed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().first()
        }
        testScheduler.runCurrent()

        // 50-items scenario in miniature: only the FIRST popped row may be probed.
        val (driveA, uidA) = db.insertRow(priority = 0)
        val (driveB, uidB) = db.insertRow(priority = 1)

        assertTrue(sync.send(force = true))
        val failed = itemFailed.await()
        assertEquals(uidA, failed.uniqueId)
        sync.clearCheckout(timeoutMs = 5_000) // pass aborted; wait for the worker to finish

        val rowA = db.outbox.selectByDriveAndUnique(driveA, uidA)
        val rowB = db.outbox.selectByDriveAndUnique(driveB, uidB)
        assertNotNull(rowA); assertNotNull(rowB)
        // Probe row: checked back in UNCHARGED (attempt budget untouched), backoff stamped.
        assertEquals(0L, rowA.checkOutCount, "connectivity failure must not charge the retry budget")
        assertTrue(rowA.nextRunTime > 0, "probe row still gets a rate-bound nextRunTime")
        // Second row: never popped — the circuit breaker aborted the pass.
        assertEquals(0L, rowB.checkOutCount)
        assertEquals(0L, rowB.nextRunTime, "row B must be untouched — pass aborted after the first probe")
        assertEquals(0, uploader.uploaded.size)
    }

    @Test
    fun aFailedAttemptLogsTheWholeErrorWithItsMessage() = runOutboxTest { db ->
        val logged = atomic(emptyList<Pair<String, Throwable?>>())
        val writers = Logger.config.logWriterList
        Logger.setLogWriters(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (severity == Severity.Warn) logged.update { it + (message to throwable) }
            }
        })
        try {
            val failures = listOf(
                NetworkException(kotlinx.io.IOException("no route")),
                id.homebase.api.client.StorageFullException(retryAfter = null, problem = null),
                id.homebase.api.client.ServerException(500, null, null),
            )
            failures.forEach { failure ->
                val eventBus = EventBus()
                val sync = OutboxSync(db, TestUploader().apply { failureException = failure }, eventBus, backgroundScope)
                val failed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().first() }
                testScheduler.runCurrent()
                val (_, uid) = db.insertRow(priority = 0)
                assertTrue(sync.send(force = true))
                failed.await()
                sync.clearCheckout(timeoutMs = 5_000)
                assertTrue(logged.value.any { (message, error) -> uid.toString() in message && (error === failure || failure.toString() in message) }, "$failure")
            }
        } finally {
            Logger.setLogWriters(writers)
        }
    }

    @Test
    fun waitingOnOwnPeerSend_keepsTheRowUnchargedUntilOurServersNextAttempt() = runOutboxTest { db ->
        val nextAttempt = id.homebase.api.common.time.UnixTimeUtc.now().milliseconds + 3_600_000
        val uploader = TestUploader().apply {
            failureException = id.homebase.api.client.drives.query.WaitingOnOwnPeerSend(
                Uuid.random(), id.homebase.api.common.OdinId("author.example.com"), nextAttempt,
            )
        }
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = EventBus(), scope = backgroundScope)
        val (drive, uid) = db.insertRow(priority = 0)

        assertTrue(sync.send(force = true))
        // Waiting isn't a failure, so no event says it was checked back in: watch the row.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) {
                while (db.outbox.selectByDriveAndUnique(drive, uid)?.nextRunTime == 0L) kotlinx.coroutines.delay(10)
            }
        }
        sync.clearCheckout(timeoutMs = 5_000)

        val row = db.outbox.selectByDriveAndUnique(drive, uid)
        assertNotNull(row, "a change waiting on our own earlier send must not be dropped")
        assertEquals(0L, row.checkOutCount, "waiting on our own send must not use up the retry budget")
        assertEquals(nextAttempt, row.nextRunTime)
    }

    @Test
    fun storageFull_keepsTheRowUnchargedUntilRetryAfter() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader().apply {
            failureException = id.homebase.api.client.StorageFullException(retryAfter = 3600.seconds, problem = null)
        }
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)

        val itemFailed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().first()
        }
        testScheduler.runCurrent()

        val (drive, uid) = db.insertRow(priority = 0)
        val before = id.homebase.api.common.time.UnixTimeUtc.now().milliseconds

        assertTrue(sync.send(force = true))
        assertEquals(uid, itemFailed.await().uniqueId)
        sync.clearCheckout(timeoutMs = 5_000)

        val row = db.outbox.selectByDriveAndUnique(drive, uid)
        assertNotNull(row, "a storage-full message must not be dropped")
        assertEquals(0L, row.checkOutCount, "storage full must not use up the retry budget")
        assertTrue(row.nextRunTime >= before + 3_590_000, "it waits out Retry-After, not the 30s backoff")
        val snapshot = sync.pendingRowSnapshot(drive, uid)!!
        assertEquals(id.homebase.api.client.FailureKind.StorageFull, snapshot.lastError?.kind)
        assertEquals("$uid\n${uploader.failureException}", snapshot.errorReport)
        assertEquals(0, uploader.uploaded.size)
    }

    @Test
    fun forcedDrain_lowerPriorityNumberDrainsFirst() = runOutboxTest { db ->
        val eventBus = EventBus()
        val uploader = TestUploader()
        val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)

        val completed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()

        // Chat-style row (priority 1) enqueued FIRST; location-style row (priority 0) second.
        val (_, chatUid) = db.insertRow(priority = 1)
        val (_, locationUid) = db.insertRow(priority = 0)

        assertTrue(sync.send(force = true))
        completed.await()

        assertEquals(
            listOf(locationUid, chatUid),
            uploader.uploaded.map { it.uniqueId },
            "checkout is ORDER BY priority ASC — priority 0 (location) must outrank 1 (chat/moments)",
        )
        sync.clearCheckout(timeoutMs = 5_000)
    }

    /**
     * #1467: iOS suspends the process ~1s after backgrounding, freezing an in-flight upload
     * POST mid-transfer. The drain must hold a background execution assertion for exactly as
     * long as a worker is running — begun on the first worker, ended once the last one is
     * done and before the backoff sleep.
     */
    @Test
    fun drainHoldsABackgroundAssertionForTheDurationOfThePass() = runOutboxTest { db ->
        val eventBus = EventBus()
        val begun = atomic(0)
        val ended = atomic(0)

        val sync = OutboxSync(
            databaseManager = db,
            uploader = TestUploader(),
            eventBus = eventBus,
            scope = backgroundScope,
            beginBackgroundAssertion = {
                begun.incrementAndGet()
                object : BackgroundExecutionAssertion {
                    override fun end() { ended.incrementAndGet() }
                }
            },
        )
        sync.setOnline(true)

        val completed = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()

        db.insertRow()

        assertTrue(sync.send())
        advanceUntilIdle()
        completed.await()

        assertEquals(1, begun.value, "one assertion per drain pass, not one per row or per worker")
        assertEquals(1, ended.value, "the assertion must be released once the pass is idle")
    }

    /** An offline drain never starts a worker, so it must not ask the OS for a window either. */
    @Test
    fun skippedOfflineDrainTakesNoBackgroundAssertion() = runOutboxTest { db ->
        // isOnline is already false at construction; no setOnline(false) needed.
        val sync = OutboxSync(
            databaseManager = db,
            uploader = TestUploader(),
            eventBus = EventBus(),
            scope = backgroundScope,
            beginBackgroundAssertion = { fail("offline send() must not begin a background assertion") },
        )

        assertFalse(sync.send(), "send() must decline while offline")
        advanceUntilIdle()
    }

    private class DecodingUploader : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            OutboxSerializer.decode<UploadFileRequest>(outboxRecord)
        }
    }

    @Test
    fun undecodableRow_isDroppedOnFirstAttempt() = runOutboxTest { db ->
        val eventBus = EventBus()
        val sync = OutboxSync(
            databaseManager = db, uploader = DecodingUploader(), eventBus = eventBus, scope = backgroundScope
        )
        sync.setOnline(true)

        val events = mutableListOf<BackendEvent.OutboxEvent>()
        val collectorJob = backgroundScope.launch {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent>().collect { events.add(it) }
        }
        val completedDeferred = async {
            eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first()
        }
        testScheduler.runCurrent()

        val uniqueId = Uuid.random()
        db.outbox.insert(
            driveId = Uuid.random(),
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = 0,
            uploadType = 0,
            json = """{"driveId":"${Uuid.random()}","removedField":1}""".encodeToByteArray(),
            filePaths = null,
        )

        try { sync.send() } catch (_: Exception) {}
        advanceUntilIdle()
        completedDeferred.await()
        advanceUntilIdle()

        val dropped = events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().single()
        assertEquals(0L, db.outbox.count(), "undecodable row must leave the outbox")
        assertEquals(uniqueId, dropped.uniqueId)
        assertEquals(1, dropped.attempts, "decode failure must not be retried")
        assertTrue(dropped.reason!!.contains("undecodable UploadFileRequest"), "reason was: ${dropped.reason}")
        assertTrue(events.filterIsInstance<BackendEvent.OutboxEvent.ItemFailed>().isEmpty(), "no charged-retry failure event")
        assertTrue(events.filterIsInstance<BackendEvent.OutboxEvent.ItemCompleted>().isEmpty())

        collectorJob.cancel()
        sync.clearCheckout(timeoutMs = 5_000)
    }

    @Test
    fun nextScheduledReturnsEarliestWaitingRowNotMostUrgent() = runOutboxSyncTest { db, _ ->
        val driveId = Uuid.random()
        val urgent = Uuid.random()
        val lowPriority = Uuid.random()
        db.outbox.insert(driveId, urgent, null, 1L, 0L, byteArrayOf(1), null)
        db.outbox.insert(driveId, lowPriority, null, 100L, 0L, byteArrayOf(2), null)
        db.outbox.setNextRunTime(driveId, urgent, 4_000_000L)
        db.outbox.setNextRunTime(driveId, lowPriority, 30_000L)

        assertEquals(30_000L, db.outbox.nextScheduled()!!.milliseconds)
    }

    private val replaceDrive = Uuid.random()

    private fun upload(uniqueId: Uuid, vararg paths: String) = UploadFileRequest(
        driveId = replaceDrive,
        keyHeader = KeyHeader(ByteArray(16), SecureByteArray(ByteArray(16))),
        metadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = true,
            appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 7878, content = "{}"),
        ),
        payloads = paths.mapIndexed { i, path -> PayloadFile(key = "p$i", filePath = path, contentType = "image/jpeg") },
    )

    private fun FakeFileSystem.file(path: String) = path.toPath().also { p ->
        p.parent?.let { createDirectories(it) }
        write(p) { writeUtf8("x") }
    }

    @Test
    fun aReplacedRowsFilesAndHlsFolderAreDeleted() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val old = fs.file("/cache/outbox-temp/old.enc")
        val oldHls = fs.file("/cache/outbox-temp/hls_old/index.ts")
        val fresh = fs.file("/cache/outbox-temp/new.enc")
        sync.tryEnqueue(upload(id, old.toString(), oldHls.toString()), sendNow = false)

        sync.replaceEnqueue(upload(id, fresh.toString()), sendNow = false)
        advanceUntilIdle()
        runCurrent() // the outbox works on backgroundScope, which advanceUntilIdle doesn't wait for

        assertFalse(fs.exists(old), "the replaced row's file goes with it")
        assertFalse(fs.exists(oldHls.parent!!), "and so does its hls_ folder")
        assertTrue(fs.exists(fresh), "the new request's file stays")
    }

    @Test
    fun filesTheNewRequestReusesAreKept() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val shared = fs.file("/cache/outbox-temp/shared.enc")
        val hls = fs.file("/cache/outbox-temp/hls_shared/index.ts")
        val dropped = fs.file("/cache/outbox-temp/dropped.enc")
        sync.tryEnqueue(upload(id, shared.toString(), hls.toString(), dropped.toString()), sendNow = false)

        sync.replaceEnqueue(upload(id, shared.toString(), "/cache/outbox-temp/hls_shared/other.ts"), sendNow = false)
        advanceUntilIdle()
        runCurrent()

        assertTrue(fs.exists(shared), "a file both requests use stays")
        assertTrue(fs.exists(hls), "an hls_ folder the new request also uses stays")
        assertFalse(fs.exists(dropped), "a file only the old request used goes")
    }

    @Test
    fun replacingARowMidUploadLeavesItsFilesToTheUpload() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val inFlight = fs.file("/cache/outbox-temp/in-flight.enc")
        sync.tryEnqueue(upload(id, inFlight.toString()), sendNow = false)
        assertNotNull(db.outbox.checkout(), "the row is now mid-upload")

        sync.replaceEnqueue(upload(id, fs.file("/cache/outbox-temp/new.enc").toString()), sendNow = false)
        advanceUntilIdle()
        runCurrent()

        assertTrue(fs.exists(inFlight), "an upload in progress still reads its file")
        sync.clearCheckout(timeoutMs = 5_000)  // drain before db.close(); see file kdoc
    }

    /** Holds the first upload until [release], then fails it with what it's given; later uploads succeed. */
    private class GatedUploader : OutboxUploader {
        val started = CompletableDeferred<Unit>()
        private val outcome = CompletableDeferred<Throwable>()
        private val calls = atomic(0)
        fun release(failure: Throwable) = outcome.complete(failure)
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            if (calls.incrementAndGet() > 1) return
            started.complete(Unit)
            throw outcome.await()
        }
    }

    private suspend fun TestScope.replaceMidUpload(
        db: DatabaseManager,
        failure: Throwable,
    ): Triple<FakeFileSystem, List<okio.Path>, okio.Path> {
        val fs = FakeFileSystem()
        val uploader = GatedUploader()
        val sync = OutboxSync(db, uploader, EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val shared = fs.file("/cache/outbox-temp/media.enc")
        val ownHls = fs.file("/cache/outbox-temp/hls_own/index.ts")
        val own = fs.file("/cache/outbox-temp/overflow.enc")
        sync.tryEnqueue(upload(id, shared.toString(), own.toString(), ownHls.toString(), "content://media/1"), sendNow = false)
        sync.setOnline(true)
        sync.send()
        uploader.started.await()

        sync.replaceEnqueue(upload(id, shared.toString(), fs.file("/cache/outbox-temp/overflow2.enc").toString()), sendNow = false)
        uploader.release(failure)
        advanceUntilIdle()
        runCurrent()
        return Triple(fs, listOf(own, ownHls.parent!!), shared)
    }

    @Test
    fun aRowReplacedMidUploadThenDroppedKeepsTheMediaItsReplacementReuses() = runOutboxTest { db ->
        val (fs, own, shared) = replaceMidUpload(db, NotFoundException())
        assertTrue(fs.exists(shared), "the replacement still sends the media both requests list")
        own.forEach { assertFalse(fs.exists(it), "$it only the dropped row used goes") }
    }

    @Test
    fun aRowReplacedMidUploadThatFailsAndIsGoneDeletesItsOwnFiles() = runOutboxTest { db ->
        val (fs, own, shared) = replaceMidUpload(db, Exception("server hiccup"))
        assertTrue(fs.exists(shared), "the replacement still sends the media both requests list")
        own.forEach { assertFalse(fs.exists(it), "$it is deleted by the attempt that found its row gone") }
    }

    @Test
    fun aDroppedRowsFilesAreDeleted() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val uploader = TestUploader().apply { failureException = NotFoundException() }
        val eventBus = EventBus()
        val sync = OutboxSync(db, uploader, eventBus, backgroundScope, fileSystem = fs)
        sync.setOnline(true)
        val dropped = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.OutboxItemDropped>().first() }
        testScheduler.runCurrent()
        val file = fs.file("/cache/outbox-temp/dropped.enc")
        val hls = fs.file("/cache/outbox-temp/hls_dropped/index.ts")
        sync.tryEnqueue(upload(Uuid.random(), file.toString(), hls.toString()), sendNow = false)
        sync.send()
        advanceUntilIdle()
        runCurrent()
        dropped.await()

        assertEquals(0L, db.outbox.count(), "a permanent failure drops the row")
        assertFalse(fs.exists(file))
        assertFalse(fs.exists(hls.parent!!))
    }

    @Test
    fun aCancelledRowsFilesAndHlsFolderAreDeleted() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val file = fs.file("/cache/outbox-temp/photo.enc")
        val hls = fs.file("/cache/outbox-temp/hls_video/index.ts")
        sync.tryEnqueue(upload(id, file.toString(), hls.toString()), sendNow = false)

        assertEquals(CancelOutcome.CancelledCreate, sync.cancelPending(replaceDrive, id))

        assertFalse(fs.exists(file), "a cancelled send's file goes with it before cancelPending returns")
        assertFalse(fs.exists(hls.parent!!), "and so does its hls_ folder")
    }

    @Test
    fun aCancelledEditsFileIsDeletedAndItsContentUriLeftAlone() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope, fileSystem = fs)
        val id = Uuid.random()
        val file = fs.file("/cache/outbox-temp/edit.enc")
        val edit = UpdateFileByUniqueIdRequest(
            driveId = replaceDrive,
            uniqueId = id,
            keyHeader = null,
            instructions = FileUpdateInstructionSet(ByteArray(16), UpdateLocale.Local, emptyList(), UpdateManifest()),
            metadata = upload(id).metadata,
            payloads = listOf(
                PayloadFile(key = "p0", filePath = file.toString(), contentType = "image/jpeg"),
                PayloadFile(key = "p1", filePath = "content://media/external/1", contentType = "image/jpeg"),
            ),
        )
        sync.tryEnqueue(edit, sendNow = false)

        assertEquals(CancelOutcome.Cancelled, sync.cancelPending(replaceDrive, id))

        assertEquals(null, db.outbox.selectByDriveAndUnique(replaceDrive, id), "the row is gone")
        assertFalse(fs.exists(file), "a cancelled edit's file goes with it")
    }

    @Test
    fun stopUploadStopsARunningCreateAndDropsItsRowAndFiles() = runOutboxTest { db ->
        val fs = FakeFileSystem()
        val uploadStarted = CompletableDeferred<Unit>()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                uploadStarted.complete(Unit)
                kotlinx.coroutines.delay(600_000)
                error("the stop should have ended this upload")
            }
        }
        val eventBus = EventBus()
        val sync = OutboxSync(db, uploader, eventBus, backgroundScope, fileSystem = fs)
        sync.setOnline(true)
        val events = mutableListOf<BackendEvent.OutboxEvent>()
        backgroundScope.launch { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent>().collect { events.add(it) } }
        val drained = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
        runCurrent()
        val id = Uuid.random()
        val file = fs.file("/cache/outbox-temp/big.enc")
        sync.tryEnqueue(upload(id, file.toString()), sendNow = false)
        var watchEnded = false
        sync.watchAttempt(replaceDrive, id, onProgress = {}, onEnd = { watchEnded = true })
        sync.send()
        uploadStarted.await()
        assertEquals(CancelOutcome.InFlight(isCreate = true), sync.cancelPending(replaceDrive, id))

        assertEquals(CancelOutcome.Stopped, sync.stopUpload(replaceDrive, id))
        drained.await()

        assertEquals(null, db.outbox.selectByDriveAndUnique(replaceDrive, id), "the stopped create's row is gone")
        assertFalse(fs.exists(file), "and so is its file")
        advanceUntilIdle()
        assertTrue(events.none { it is BackendEvent.OutboxEvent.ItemFailed || it is BackendEvent.OutboxEvent.OutboxItemDropped })
        assertTrue(BackendEvent.OutboxEvent.ItemStopped(replaceDrive, id) in events)
        assertTrue(watchEnded, "whoever watched the upload hears that it ended")
    }

    @Test
    fun twoStopsOfOneUploadReportItStoppedOnce() = runOutboxTest { db ->
        val uploadStarted = CompletableDeferred<Unit>()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                uploadStarted.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val eventBus = EventBus()
        val sync = OutboxSync(db, uploader, eventBus, backgroundScope)
        sync.setOnline(true)
        val drained = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
        runCurrent()
        val id = Uuid.random()
        sync.tryEnqueue(upload(id), sendNow = false)
        sync.send()
        uploadStarted.await()

        val first = async { sync.stopUpload(replaceDrive, id) }
        val second = async { sync.stopUpload(replaceDrive, id) }

        assertEquals(
            listOf(CancelOutcome.Stopped, CancelOutcome.NothingPending),
            listOf(first.await(), second.await()).sortedBy { it != CancelOutcome.Stopped },
            "only the stop that cancelled it reports it stopped",
        )
        drained.await()
    }

    @Test
    fun stopUploadOfAnUploadThatAlreadyFinishedIsNotStopped() = runOutboxTest { db ->
        val eventBus = EventBus()
        val sync = OutboxSync(db, TestUploader(), eventBus, backgroundScope)
        sync.setOnline(true)
        val completed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.ItemCompleted>().first() }
        val drained = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
        runCurrent()
        val id = Uuid.random()
        sync.tryEnqueue(upload(id), sendNow = false)
        sync.send()
        completed.await()

        assertEquals(CancelOutcome.NothingPending, sync.stopUpload(replaceDrive, id), "a sent create was not stopped")
        drained.await()
    }

    @Test
    fun stopUploadLeavesARunningEditAlone() = runOutboxTest { db ->
        val uploadStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                uploadStarted.complete(Unit)
                release.await()
            }
        }
        val eventBus = EventBus()
        val sync = OutboxSync(db, uploader, eventBus, backgroundScope)
        sync.setOnline(true)
        val drained = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
        runCurrent()
        val id = Uuid.random()
        sync.tryEnqueue(replaceDrive, id, priority = 100, uploadType = DriveOutboxUploader.UpdateFile, json = "{}")
        sync.send()
        uploadStarted.await()

        assertEquals(CancelOutcome.InFlight(isCreate = false), sync.stopUpload(replaceDrive, id))
        assertNotNull(db.outbox.selectByDriveAndUnique(replaceDrive, id), "the edit keeps running")
        release.complete(Unit)
        drained.await()
    }

    @Test
    fun stopUploadLeavesARowNoWorkerHereHolds() = runOutboxTest { db ->
        val sync = OutboxSync(db, TestUploader(), EventBus(), backgroundScope)
        val id = Uuid.random()
        sync.tryEnqueue(upload(id), sendNow = false)
        assertNotNull(db.outbox.checkout())

        assertEquals(CancelOutcome.InFlight(isCreate = true), sync.stopUpload(replaceDrive, id))
        assertNotNull(db.outbox.selectByDriveAndUnique(replaceDrive, id))
        sync.clearCheckout(timeoutMs = 5_000)
    }
}
