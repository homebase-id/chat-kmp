package id.homebase.photobase.backup

import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

class BackupLedgerTest {
    private val db: DatabaseManager = testDatabase()
    private var now = 1_000_000L
    private val ledger = BackupLedger(db.deviceBackup) { now }

    @AfterTest
    fun close() = db.close()

    private suspend fun stateOf(id: String) = ledger.row(id)?.state

    @Test
    fun aCheckClearsOnlyTheRequestItRead() = runTest {
        ledger.requestDeletionCheck()
        val read = ledger.deletionCheckRequest()
        ledger.requestDeletionCheck()

        ledger.markDeletionsChecked(answered = read)
        assertNotNull(ledger.deletionCheckRequest())

        ledger.markDeletionsChecked(answered = ledger.deletionCheckRequest())
        assertNull(ledger.deletionCheckRequest())
    }

    @Test
    fun forgettingStartsTheCrashCountsAgain() = runTest {
        val id = Uuid.random()
        repeat(2) { ledger.prepareStarting(id) }
        ledger.clear()
        assertEquals(0L, ledger.unfinishedPrepares(id))
    }

    @Test
    fun reapplyingTheSameListingChangesNothing() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", Uuid.random(), 10)
        ledger.markDone("a")

        ledger.apply(fullListing(asset("a")), null)

        assertEquals(BackupState.Done.code, stateOf("a"))
    }

    @Test
    fun anEditedAssetIsHashedAgain() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", Uuid.random(), 10)
        ledger.markDone("a")

        ledger.apply(DeviceChanges(listOf(asset("a", modifiedAtMs = 2000)), emptyList(), emptyMap(), null), null)

        val row = ledger.row("a")!!
        assertEquals(BackupState.New.code, row.state)
        assertEquals(null, row.uniqueId)
        assertEquals("ff", row.contentHash, "kept, so the re-hash can say whether the bytes really changed")
    }

    @Test
    fun aSizeLearnedByHashingSticksAndShowsOnceEveryRowHasOne() = runTest {
        val listing = fullListing(asset("a").copy(sizeBytes = null), asset("b").copy(sizeBytes = null))
        ledger.apply(listing, null)
        assertEquals(null, ledger.counts().remainingBytes, "unknown, not 0 B")

        ledger.markHashed("a", "ff", Uuid.random(), 300)
        ledger.markDone("a")
        assertEquals(300, ledger.counts().doneBytes)
        assertEquals(null, ledger.counts().remainingBytes)

        ledger.markHashed("b", "ee", Uuid.random(), 200)
        ledger.apply(listing, null)

        assertEquals(BackupState.Done.code, stateOf("a"), "a listing with no size doesn't restart a row that has one")
        assertEquals(300, ledger.counts().doneBytes)
        assertEquals(200, ledger.counts().remainingBytes)
    }

    @Test
    fun hashingNeverReplacesASizeTheListingGave() = runTest {
        ledger.apply(fullListing(asset("a")), null)

        ledger.markHashed("a", "ff", Uuid.random(), 999)
        ledger.apply(fullListing(asset("a")), null)

        assertEquals(10, ledger.row("a")?.size)
        assertEquals(BackupState.Hashed.code, stateOf("a"))
    }

    @Test
    fun aBackgroundWakeIsRememberedOnceAcrossProcesses() = runTest {
        assertEquals(false, ledger.takeWokenInBackground())
        ledger.markWokenInBackground()

        val nextProcess = BackupLedger(db.deviceBackup) { now }

        assertEquals(true, nextProcess.takeWokenInBackground())
        assertEquals(false, nextProcess.takeWokenInBackground())
    }

    @Test
    fun anAssetTheOsSaysIsGoneIsDeletedOnDevice() = runTest {
        ledger.apply(fullListing(asset("a")), null)

        ledger.apply(DeviceChanges(emptyList(), listOf("a"), emptyMap(), null), null)

        assertEquals(BackupState.DeletedOnDevice.code, stateOf("a"))
    }

    @Test
    fun deletionsAreFoundByDiffingAgainstTheCurrentIds() = runTest {
        ledger.apply(fullListing(asset("a"), asset("b")), null)

        ledger.apply(DeviceChanges(emptyList(), emptyList(), emptyMap(), setOf("b")), null)

        assertEquals(BackupState.DeletedOnDevice.code, stateOf("a"))
        assertEquals(BackupState.New.code, stateOf("b"))
    }

    @Test
    fun aDeltaWithoutCurrentIdsDeletesNothing() = runTest {
        ledger.apply(fullListing(asset("a")), null)

        ledger.apply(DeviceChanges(emptyList(), emptyList(), emptyMap(), null), null)

        assertEquals(BackupState.New.code, stateOf("a"))
    }

    @Test
    fun anAssetBackOnTheDeviceIsBackedUpAgain() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        ledger.apply(DeviceChanges(emptyList(), listOf("a"), emptyMap(), null), null)

        ledger.apply(fullListing(asset("a")), null)

        assertEquals(BackupState.New.code, stateOf("a"))
    }

    @Test
    fun onlyNewFromNowSkipsOlderAssets() = runTest {
        ledger.apply(fullListing(asset("old", createdAtMs = 500), asset("new", createdAtMs = 1500)), onlyNewFromMs = 1000)

        assertEquals(BackupState.Skipped.code, stateOf("old"))
        assertEquals(BackupState.New.code, stateOf("new"))
    }

    @Test
    fun aLargeListingTakesTheSamePath() = runTest {
        val assets = List(600) { asset("a$it") }.toTypedArray()
        ledger.apply(fullListing(*assets), null)
        ledger.markHashed("a0", "ff", Uuid.random(), 10)
        ledger.markDone("a0")

        ledger.apply(fullListing(*assets), null)

        assertEquals(BackupState.Done.code, stateOf("a0"))
        assertEquals(599, ledger.counts().pending)
    }

    @Test
    fun aDropGoesBackToHashedWithABackoff() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)
        ledger.markQueued("a")

        ledger.onOutboxDropped(id, "retries exhausted")

        val row = ledger.row("a")!!
        assertEquals(BackupState.Hashed.code, row.state)
        assertEquals("retries exhausted", row.lastError)
        assertEquals(now + 1.minutes.inWholeMilliseconds, row.nextAttemptAt)
    }

    @Test
    fun aRowDroppedOnEveryAttemptEndsUpFailed() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)

        repeat(BackupLedger.MAX_ATTEMPTS) {
            ledger.markQueued("a")
            ledger.onOutboxDropped(id, "refused")
        }

        val row = ledger.row("a")!!
        assertEquals(BackupState.Failed.code, row.state)
        assertEquals(BackupLedger.MAX_ATTEMPTS.toLong(), row.attempts)
    }

    @Test
    fun aSendThatWasNotUnderWayCostsNoAttempt() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)
        ledger.markQueued("a")

        ledger.onOutboxDropped(id, "no send under way", countsAttempt = false)

        val row = ledger.row("a")!!
        assertEquals(BackupState.Hashed.code, row.state)
        assertEquals(0, row.attempts)
    }

    @Test
    fun theSamePhotoTwiceOnTheDeviceSettlesBothRows() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a"), asset("b")), null)
        ledger.markHashed("a", "ff", id, 10)
        ledger.markHashed("b", "ff", id, 10)
        ledger.markQueued("a")
        ledger.markQueued("b")

        ledger.onOutboxCompleted(id)

        assertEquals(BackupState.Done.code, stateOf("a"))
        assertEquals(BackupState.Done.code, stateOf("b"))
    }

    @Test
    fun onceEveryPendingPhotoWaitsTheLedgerSaysWhenTheFirstIsTriedAgain() = runTest {
        ledger.apply(fullListing(asset("a"), asset("b")), null)
        assertNull(ledger.retryAt(null), "both are due")

        ledger.recordFailure(ledger.row("a")!!, "Invalid drive id")
        assertNull(ledger.retryAt(null), "b is still due")

        repeat(2) { ledger.recordFailure(ledger.row("b")!!, "later") }
        assertEquals(now + 1.minutes.inWholeMilliseconds, ledger.retryAt(null))

        now += 1.minutes.inWholeMilliseconds
        assertNull(ledger.retryAt(null), "a is due again")
    }

    @Test
    fun theFirstToBeTriedAgainIsFoundAcrossNewAndHashed() = runTest {
        ledger.apply(fullListing(asset("new"), asset("hashed")), null)
        ledger.markHashed("hashed", "hash", Uuid.random(), 10)
        repeat(2) { ledger.recordFailure(ledger.row("new")!!, "nope") }
        ledger.recordFailure(ledger.row("hashed")!!, "nope")

        assertEquals(now + 1.minutes.inWholeMilliseconds, ledger.retryAt(null), "the hashed one's minute, not the new one's two")
    }

    @Test
    fun aVideoTheRunWouldNotTakeDoesNotHideThatThePhotosWait() = runTest {
        ledger.apply(fullListing(asset("photo"), asset("video", mediaType = BackupMediaType.Video)), null)
        ledger.recordFailure(ledger.row("photo")!!, "nope")

        assertEquals(now + 1.minutes.inWholeMilliseconds, ledger.retryAt(maxVideoBytes = null))
        assertNull(ledger.retryAt(maxVideoBytes = 10), "a run that takes the video has it to start on")
    }

    @Test
    fun aPhotoHeldUntilItIsOnTheDeviceGivesNoTime() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        ledger.deferUntilOnDevice(ledger.row("a")!!)

        assertNull(ledger.retryAt(null), "most runs lift the hold before they look for work")
    }

    @Test
    fun withAHoldAmongTheWaitsTheTimeIsGivenOnlyWhenARetryComesFirst() = runTest {
        ledger.apply(fullListing(asset("held"), asset("failed")), null)
        ledger.deferUntilOnDevice(ledger.row("held")!!)
        ledger.recordFailure(ledger.row("failed")!!, "nope")
        assertEquals(now + 1.minutes.inWholeMilliseconds, ledger.retryAt(null), "the retry comes first")

        // Two minutes before the hold ends, a third failure waits four: the hold is now the first to end.
        now += (6.hours - 2.minutes).inWholeMilliseconds
        repeat(2) { ledger.recordFailure(ledger.row("failed")!!, "nope") }
        assertNull(ledger.retryAt(null), "the hold comes first")
    }

    @Test
    fun repeatedFailuresBackOffUpToSixHoursThenStopUntilRetried() = runTest {
        assertEquals(1.minutes, BackupLedger.backoff(1))
        assertEquals(2.minutes, BackupLedger.backoff(2))
        assertEquals(6.hours, BackupLedger.backoff(100))

        ledger.apply(fullListing(asset("a")), null)
        repeat(BackupLedger.MAX_ATTEMPTS) { ledger.recordFailure(ledger.row("a")!!, "nope") }

        assertEquals(BackupState.Failed.code, stateOf("a"))
        assertEquals(listOf(BackupFailure("a", "nope")), ledger.failures(10))

        ledger.requeueFailed()
        assertEquals(BackupState.New.code, stateOf("a"))
        assertEquals(0, ledger.row("a")!!.attempts)
    }

    @Test
    fun aNewAlbumScopeThrowsTheCheckpointAway() = runTest {
        ledger.saveDeviceCheckpoint(mapOf("volume" to "1"), emptySet())

        assertEquals(mapOf("volume" to "1"), ledger.deviceCheckpoint(emptySet(), forceFullScan = false))
        assertTrue(ledger.deviceCheckpoint(setOf("album"), forceFullScan = false).isEmpty())
        assertTrue(ledger.deviceCheckpoint(emptySet(), forceFullScan = true).isEmpty())
    }

    @Test
    fun ownMarkersStayOutOfTheDeviceCheckpoint() = runTest {
        ledger.saveDeviceCheckpoint(mapOf("volume" to "1"), emptySet())
        ledger.markInitialBackupDone()
        ledger.markSucceeded()

        assertEquals(mapOf("volume" to "1"), ledger.deviceCheckpoint(emptySet(), forceFullScan = false))
        assertTrue(ledger.isInitialBackupDone())
        assertEquals(now, ledger.lastSuccessMs())
    }

    @Test
    fun aBackgroundUploadThatLandsBeforeItIsMarkedSendingIsDone() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)

        ledger.onOutboxCompleted(id)
        assertEquals(BackupState.Hashed.code, stateOf("a"))
        ledger.markSending(id, taskId = 7)

        assertEquals(BackupState.Done.code, stateOf("a"))
    }

    @Test
    fun anEarlyVerdictGoesStale() = runTest {
        val id = Uuid.random()
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)

        ledger.onOutboxCompleted(id)
        now += 2.minutes.inWholeMilliseconds

        assertEquals(false, ledger.markQueued("a"))
        assertEquals(BackupState.Queued.code, stateOf("a"))
    }

    @Test
    fun dueExceptReadsPastOnlyTheSeenRowsStillDue() = runTest {
        val ids = (0 until 100).map { "a%03d".format(it) }
        ledger.apply(fullListing(*ids.map { asset(it, createdAtMs = 1000L + it.drop(1).toLong()) }.toTypedArray()), null)
        val seen = mutableSetOf<String>()
        val batches = mutableListOf<List<String>>()
        while (true) {
            val batch = ledger.dueExcept(BackupState.New, maxVideoBytes = Long.MAX_VALUE, batch = 10, newestFirst = false, seen = seen)
            if (batch.isEmpty()) break
            batches += batch.map { it.deviceAssetId }
            seen += batches.last()
            // Hashing moves most rows on; one per batch is still in flight, so still due.
            batch.drop(1).forEach { ledger.markHashed(it.deviceAssetId, "ff", Uuid.random(), 10) }
        }

        assertTrue(batches.all { it.size <= 10 }, "batch sizes ${batches.map { it.size }}")
        assertEquals(ids, batches.flatten().sorted())
    }
}
