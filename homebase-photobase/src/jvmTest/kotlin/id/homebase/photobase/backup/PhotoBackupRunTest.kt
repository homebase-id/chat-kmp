package id.homebase.photobase.backup

import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ServerException
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.photobase.PhotobaseProtocol
import io.ktor.client.request.forms.InputProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class PhotoBackupRunTest {
    private val db: DatabaseManager = testDatabase()
    private val eventBus = EventBus()
    private var now = 1_000_000L
    private val ledger = BackupLedger(db.deviceBackup) { now }
    private val source = FakeSource()
    private val probe = FakeProbe()
    private var settings = BackupSettings(enabled = true)
    private var hashTime: Duration = Duration.ZERO
    private val hashGates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val existing = mutableSetOf<Uuid>()
    private val deletedForGood = mutableSetOf<Uuid>()
    private val dedupeCalls = mutableListOf<List<Uuid>>()
    private var dedupeFailure: Exception? = null
    private var storageFull = false
    private var keyMissing = false
    private var keyMissingNow = false
    private var rearms = 0
    private var signedIn = CompletableDeferred(true)
    private val ranWithWorkLeft = mutableListOf<Boolean>()
    private var driveSignedIn = true
    private var refusesToken = false
    private val hashFailures = mutableSetOf<String>()
    private var stuckAlerts = 0
    private var continuations = 0
    private val continuationDelays = mutableListOf<Duration>()

    @AfterTest
    fun close() = db.close()

    /** Each asset's bytes are its id, so hashes are real and stable. */
    private inner class Bytes : FileOperationsProvider by NoFiles {
        override fun readFileAsFlow(path: String, chunkSize: Int): Flow<ByteArray> = flow {
            delay(hashTime)
            hashGates[path]?.await()
            if (path in hashFailures) throw IllegalStateException("unreadable")
            emit(path.encodeToByteArray())
        }
    }

    private fun idOf(assetId: String): Uuid {
        val hasher = Blake3Hasher()
        hasher.update(assetId.encodeToByteArray())
        return PhotoUniqueId.fromContentDigests(listOf(hasher.digest()))
    }

    private fun TestScope.newRun(uploader: FakeUploader): Pair<PhotoBackupRun, BackupOutboxResults> {
        val results = BackupOutboxResults(ledger, eventBus, PhotobaseProtocol.DriveAlias, backgroundScope)
        val run = PhotoBackupRun(
            settings = { settings },
            ledger = ledger,
            source = source,
            hasher = Bytes().let { AssetHasher(HashedExports(source, it), it) },
            dedupe = { ids ->
                dedupeCalls += ids
                dedupeFailure?.let { throw it }
                OnServer(ids.filter { it in existing }.toSet(), ids.filter { it in deletedForGood }.toSet())
            },
            uploader = uploader,
            results = results,
            probe = probe,
            auth = { signedIn.await() },
            scheduler = object : BackupScheduler {
                override fun rearm(settings: BackupSettings) { rearms++ }
                override fun onBackupRan(workLeft: Boolean) { ranWithWorkLeft += workLeft }
                override fun continueSoon(settings: BackupSettings, after: Duration) {
                    continuations++
                    continuationDelays += after
                }
                override suspend fun alertBackupStuck() { stuckAlerts++ }
            },
            isStorageFull = { storageFull },
            drive = object : BackupDrive {
                override val notReady get() = BackupPauseReason.NeedsSignIn.takeIf { keyMissing }
                override suspend fun notReadyNow() = BackupPauseReason.NeedsSignIn.takeIf { keyMissingNow }
                override val signedIn get() = driveSignedIn
                override suspend fun signOutIfRefused() = refusesToken.also { if (it) driveSignedIn = false }
            },
        )
        return run to results
    }

    private fun TestScope.request(limit: Duration? = null, trigger: BackupTrigger = BackupTrigger.Periodic) =
        BackupRunRequest(trigger, BackupBudget(limit, testTimeSource))

    private fun TestScope.uploader(sendTime: Duration = 1.seconds) = FakeUploader(eventBus, backgroundScope, sendTime)

    private suspend fun state(id: String) = ledger.row(id)?.state

    @Test
    fun aSignInLostDuringARunPausesItWithoutChargingThePhotosLeft() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        // Signed out mid-run: the server reads fail for want of credentials, not because of the photos.
        driveSignedIn = false
        dedupeFailure = IllegalStateException("Required value was null.")
        val (run, _) = newRun(uploader())

        val outcome = run.run(request())
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Paused, outcome)
        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertEquals(0L, ledger.counts().failed)
        assertEquals(0, ledger.row("a")?.attempts)
    }

    @Test
    fun aRefusedTokenSignsPhotosOutAndPausesWithoutChargingThePhotos() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        refusesToken = true
        dedupeFailure = UnauthorizedException()
        val (run, _) = newRun(uploader())

        val outcome = run.run(request())
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Paused, outcome)
        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertFalse(driveSignedIn, "signed out, so the Set up shows")
        assertEquals(0, ledger.row("a")?.attempts)
    }

    @Test
    fun aSignInSwappedMidReadPausesWithoutChargingThePhotos() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        dedupeFailure = IllegalStateException("read failed", AppNotSignedIn("photobase"))
        val (run, _) = newRun(uploader())

        val outcome = run.run(request())
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Paused, outcome)
        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertEquals(0, ledger.row("a")?.attempts)
    }

    @Test
    fun aPhotoThatFailsToHashWhileSignedOutIsItsOwnFailureNotTheSignIns() = runTest {
        source.next = fullListing(asset("a"))
        hashFailures += "a"
        driveSignedIn = false
        val (run, _) = newRun(uploader())

        run.run(request())
        advanceUntilIdle()

        assertEquals(1, ledger.row("a")?.attempts)
    }

    @Test
    fun withoutTheDriveKeyNothingIsHashedSentOrCounted() = runTest {
        keyMissing = true
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val outcome = run.run(request())
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Paused, outcome)
        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())
        assertEquals(0L, ledger.counts().failed)
        assertTrue(rearms > 0, "rearmed as the other pauses are")
    }

    @Test
    fun everyTriggerPausesTheSameWayWhileTheKeyIsMissing() = runTest {
        keyMissing = true
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        for (trigger in listOf(BackupTrigger.Foreground, BackupTrigger.UserRequested, BackupTrigger.BackgroundRefresh, BackupTrigger.Push)) {
            assertEquals(BackupRunOutcome.Paused, run.run(request(trigger = trigger)), "$trigger")
            assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        }
        advanceUntilIdle()
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())
    }

    @Test
    fun aSavedKeyTheServerNoLongerCarriesPausesBeforeAnythingIsSent() = runTest {
        keyMissingNow = true
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        assertEquals(BackupRunOutcome.Paused, run.run(request()))
        advanceUntilIdle()

        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())
    }

    @Test
    fun onceTheKeyArrivesTheNextRunBacksUpAndRetriesPhotosThatFailedWithoutIt() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val failing = uploader()
        failing.result = { throw IllegalStateException("not yet") }
        newRun(failing).first.run(request())
        advanceUntilIdle()
        // As phones recorded it before the pause: every attempt charged, then FAILED.
        repeat(10) { ledger.row("a")?.let { ledger.recordFailure(it, FileDecryptionException.NoDriveKey(PhotobaseProtocol.DriveAlias).message!!) } }
        assertEquals(BackupState.Failed.code, state("a"))

        val uploader = uploader()
        newRun(uploader).first.run(request())
        advanceUntilIdle()

        assertTrue("a" in uploader.handedOff, "put back to pending")
        assertEquals(BackupState.Done.code, state("a"))
    }

    @Test
    fun aKeyLostInTheMiddleOfARunStopsItWithoutChargingThePhoto() = runTest {
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        val uploader = uploader()
        uploader.result = { throw FileDecryptionException.NoDriveKey(PhotobaseProtocol.DriveAlias) }
        val (run, _) = newRun(uploader)

        assertEquals(BackupRunOutcome.Paused, run.run(request()))
        advanceUntilIdle()

        assertEquals(BackupPauseReason.NeedsSignIn, run.status.value.pauseReason)
        assertTrue(listOf("a", "b", "c").all { ledger.row(it)!!.attempts == 0L })
        assertTrue(uploader.handedOff.size <= 2, "it doesn't go on past the photos already being prepared")
    }

    @Test
    fun everythingEndsUpBackedUp() = runTest {
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val outcome = run.run(request())
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Finished, outcome)
        assertEquals(setOf("a", "b", "c"), uploader.handedOff.toSet())
        assertEquals(3, uploader.handedOff.size)
        assertEquals(3, ledger.counts().done)
        assertEquals(0, ledger.counts().pending)
        assertTrue(ledger.isInitialBackupDone())
    }

    @Test
    fun aSlowerPaceStillBacksEverythingUpAndEnds() = runTest {
        for (state in listOf(probe.state.copy(isCharging = false), probe.state.copy(isWarm = true))) {
            probe.state = state
            val names = List(6) { "${state.isWarm}-$it" }
            source.next = fullListing(*names.map { asset(it) }.toTypedArray())
            val uploader = uploader()
            val (run, _) = newRun(uploader)

            val outcome = run.run(request())
            advanceUntilIdle()

            assertEquals(BackupRunOutcome.Finished, outcome, "$state")
            assertEquals(names.toSet(), uploader.handedOff.toSet(), "$state")
        }
    }

    @Test
    fun aPhotoDeletedForGoodFromTheBinIsSkippedNotSentNorCountedBackedUp() = runTest {
        source.next = fullListing(asset("kept"), asset("binned"))
        deletedForGood += idOf("binned")
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(listOf("kept"), uploader.handedOff)
        assertEquals(BackupState.Skipped.code, state("binned"))
        assertEquals(1, ledger.counts().done)
    }

    @Test
    fun aFinishedHashReachesUploadWhileAnotherIsStillHashing() = runTest {
        // The slow hash ends only once the fast photo reaches upload, so waiting for hashing can't pass.
        val slowHash = CompletableDeferred<Unit>()
        hashGates["slow"] = slowHash
        source.next = fullListing(asset("fast"), asset("slow"))
        val uploader = uploader()
        uploader.result = {
            slowHash.complete(Unit)
            HandOffResult.Queued
        }
        val (run, _) = newRun(uploader)

        run.run(request())

        assertEquals(setOf("fast", "slow"), uploader.handedOff.toSet())
    }

    @Test
    fun aPushWakeHashesAtMostOnePhotoAheadOfPreparing() = runTest {
        assertEquals(1, hashedAheadOfPreparing(BackupTrigger.Push, limit = 25.seconds))
    }

    @Test
    fun aRefreshWakeHashesAtMostOnePhotoAheadOfPreparing() = runTest {
        assertEquals(1, hashedAheadOfPreparing(BackupTrigger.BackgroundRefresh, limit = 25.seconds))
    }

    @Test
    fun anAndroidPushRunWithAWorkersMinutesStillHashesAhead() = runTest {
        assertEquals(8, hashedAheadOfPreparing(BackupTrigger.Push, limit = 9.minutes))
    }

    @Test
    fun anOutageInAPushWakeEndsTheRunBeforeItsBudget() = runTest {
        dedupeFailure = NetworkException(IOException("no route to host"))
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        val started = testTimeSource.markNow()

        run.run(request(limit = 25.seconds, trigger = BackupTrigger.Push))

        assertTrue(started.elapsedNow() < 25.seconds)
        assertTrue(uploader.handedOff.isEmpty())
        assertEquals(1, listOf("a", "b", "c").count { state(it) != BackupState.New.code })
    }

    @Test
    fun aPushWakeStopsHashingOnceThePhoneIsFull() = runTest {
        val gate = CompletableDeferred<Unit>()
        hashGates["a"] = gate
        hashTime = 1.seconds
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val going = launch { run.run(request(limit = 25.seconds, trigger = BackupTrigger.Push)) }
        advanceTimeBy(100)
        storageFull = true
        gate.complete(Unit)
        going.join()

        assertTrue(uploader.handedOff.isEmpty())
        assertEquals(1, listOf("a", "b", "c").count { state(it) != BackupState.New.code })
    }

    @Test
    fun aForegroundRunStillHashesAhead() = runTest {
        assertEquals(8, hashedAheadOfPreparing(BackupTrigger.Foreground, limit = null))
    }

    /** Ten photos, the hand-offs held: how many are hashed but not yet being prepared once hashing has had time for all. */
    private suspend fun TestScope.hashedAheadOfPreparing(trigger: BackupTrigger, limit: Duration?): Int {
        hashTime = 1.seconds
        val names = List(10) { "photo$it" }
        source.next = fullListing(*names.map { asset(it) }.toTypedArray())
        val uploader = uploader()
        val gate = CompletableDeferred<Unit>()
        uploader.handOffGate = gate
        val (run, _) = newRun(uploader)

        val going = launch { run.run(request(limit, trigger)) }
        advanceTimeBy(20.seconds)
        val hashed = names.count { state(it) != BackupState.New.code }
        val preparing = uploader.handedOff.size
        gate.complete(Unit)
        going.join()
        return hashed - preparing
    }

    @Test
    fun photosAreHashedWhileTheLoginIsStillLoading() = runTest {
        signedIn = CompletableDeferred()
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val going = launch { run.run(request()) }
        advanceTimeBy(1.seconds)

        assertEquals(BackupState.Hashed.code, state("a"))
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())

        signedIn.complete(true)
        going.join()

        assertEquals(listOf("a"), uploader.handedOff)
    }

    @Test
    fun aSignedOutRunNeverReachesTheServer() = runTest {
        signedIn = CompletableDeferred()
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val going = launch { assertEquals(BackupRunOutcome.Paused, run.run(request())) }
        advanceTimeBy(1.seconds)
        signedIn.complete(false)
        going.join()

        assertEquals(BackupPauseReason.SignedOut, run.status.value.pauseReason)
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())
    }

    @Test
    fun aBackgroundRunNeverListsEveryId() = runTest {
        val (run, _) = newRun(uploader())
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        for (trigger in listOf(BackupTrigger.Periodic, BackupTrigger.Overnight, BackupTrigger.BackgroundProcessing)) {
            now += 25.hours.inWholeMilliseconds
            run.run(request(trigger = trigger))
            advanceUntilIdle()
        }

        assertEquals(listOf(true, false, false, false), source.listingsAsked)
    }

    @Test
    fun theAppListsEveryIdAtMostOnceADay() = runTest {
        val (run, _) = newRun(uploader())

        run.run(request(trigger = BackupTrigger.Foreground))
        run.run(request(trigger = BackupTrigger.UserRequested))
        now += 24.hours.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertEquals(listOf(true, false, true), source.listingsAsked)
    }

    @Test
    fun aBackgroundRunThatListsNothingDoesNotPutOffTheDailyCheck() = runTest {
        val (run, _) = newRun(uploader())
        run.run(request(trigger = BackupTrigger.Foreground))

        now += 23.hours.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Periodic))
        now += 2.hours.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertEquals(listOf(true, false, true), source.listingsAsked)
    }

    @Test
    fun aCheckSavedUnderAClockThatWasSetBackIsDue() = runTest {
        val (run, _) = newRun(uploader())
        run.run(request(trigger = BackupTrigger.Foreground))

        now -= 1.hours.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertEquals(listOf(true, true), source.listingsAsked)
    }

    @Test
    fun aBackgroundFullScanCountsAsTheDaysCheck() = runTest {
        val (run, _) = newRun(uploader())

        run.run(request(trigger = BackupTrigger.Periodic))
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertTrue(source.checkpointsSeen.first().isEmpty(), "the first run is a full scan")
        assertEquals(listOf(false, false), source.listingsAsked)
    }

    @Test
    fun aFullScanThatListsOnlyTheAlbumChoiceIsNotTheDaysCheck() = runTest {
        source.next = DeviceChanges(emptyList(), emptyList(), mapOf("volume" to "1"), DeviceListing(onDevice = null, inChoice = emptySet()))
        val (run, _) = newRun(uploader())

        run.run(request(trigger = BackupTrigger.Periodic))
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertTrue(source.checkpointsSeen.first().isEmpty(), "the first run is a full scan")
        assertEquals(listOf(false, true), source.listingsAsked)
    }

    @Test
    fun aPressBeforeTheRunIsAnsweredByItAndOneDuringItsListingByTheNext() = runTest {
        val (run, _) = newRun(uploader())
        run.run(request(trigger = BackupTrigger.Foreground))

        run.recheckDrive()
        source.duringChanges = {
            source.duringChanges = {}
            run.recheckDrive()
        }
        run.run(request(trigger = BackupTrigger.UserRequested))
        run.run(request(trigger = BackupTrigger.Foreground))
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertEquals(listOf(true, true, true, false), source.listingsAsked)
    }

    @Test
    fun checkForMissingBackupsListsEveryIdWhateverTheLastCheck() = runTest {
        val (run, _) = newRun(uploader())
        run.run(request(trigger = BackupTrigger.Foreground))

        run.recheckDrive()
        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()

        assertEquals(listOf(true, true), source.listingsAsked)
    }

    @Test
    fun theCheckpointIsSavedOnlyWithTheChangesItCovers() = runTest {
        source.next = fullListing(asset("a"), checkpoint = mapOf("volume" to "7"))
        source.failure = IllegalStateException("library unavailable")
        val (run, _) = newRun(uploader())

        val failed = runCatching { run.run(request()) }
        assertTrue(failed.isFailure)
        assertTrue(ledger.deviceCheckpoint(emptySet(), forceFullScan = false).isEmpty())
        assertEquals(null, ledger.row("a"))

        source.failure = null
        run.run(request())
        advanceUntilIdle()

        assertEquals(mapOf("volume" to "7"), ledger.deviceCheckpoint(emptySet(), forceFullScan = false))
        run.run(request())
        assertEquals(mapOf("volume" to "7"), source.checkpointsSeen.last())
    }

    @Test
    fun aLargeLibraryIsCheckedInBatchesThatDoNotGrow() = runTest {
        val assets = (0 until 200).map { asset("a$it", createdAtMs = 1000L + it) }
        assets.forEach { existing += idOf(it.id) }
        source.next = fullListing(*assets.toTypedArray())
        // Hashed by an earlier run that ran out of time, so the whole backlog is due for a check at once.
        ledger.apply(source.next, null)
        assets.forEach { ledger.markHashed(it.id, "ff", idOf(it.id), 10) }
        val (run, _) = newRun(uploader())

        run.run(request())
        advanceUntilIdle()

        assertEquals(200, ledger.counts().done)
        assertEquals(200, dedupeCalls.sumOf { it.size })
        assertTrue(dedupeCalls.all { it.size <= 20 }, "dedupe batch sizes ${dedupeCalls.map { it.size }}")
    }

    @Test
    fun whatIsAlreadyOnTheDriveIsNeverUploaded() = runTest {
        existing += idOf("a")
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(listOf("b"), uploader.handedOff)
        assertEquals(BackupState.Done.code, state("a"))
        assertEquals(BackupState.Done.code, state("b"))
        assertEquals(setOf(idOf("a"), idOf("b")), dedupeCalls.flatten().toSet())
    }

    @Test
    fun refreshingTheStatusUploadsWhatTheDriveLostAndKeepsWhatItHas() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        run.run(request())
        advanceUntilIdle()
        existing += idOf("a")
        uploader.handedOff.clear()
        dedupeCalls.clear()

        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()
        assertTrue(dedupeCalls.isEmpty())
        assertTrue(uploader.handedOff.isEmpty())

        run.recheckDrive()
        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()

        assertEquals(setOf(idOf("a"), idOf("b")), dedupeCalls.flatten().toSet())
        assertEquals(listOf("b"), uploader.handedOff)
        assertEquals(BackupState.Done.code, state("a"))
        assertEquals(BackupState.Done.code, state("b"))
        assertEquals(2, ledger.counts().done)
    }

    @Test
    fun checkingForMissingBackupsLeavesOutPhotosOutsideTheAlbumChoiceEvenIfABackgroundRunGoesFirst() = runTest {
        source.next = fullListing(asset("camera"), asset("left"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        run.run(request())
        advanceUntilIdle()
        uploader.handedOff.clear()
        source.next = DeviceChanges(
            listOf(asset("camera")), emptyList(), mapOf("volume" to "1"),
            DeviceListing(onDevice = setOf("camera", "left"), inChoice = setOf("camera")),
        )

        run.recheckDrive()
        run.run(request(trigger = BackupTrigger.Periodic))
        assertTrue(uploader.handedOff.isEmpty(), "only the press's own listing knows the album choice")
        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()

        assertEquals(listOf("camera"), uploader.handedOff)
        assertEquals(BackupState.Done.code, state("left"))
    }

    @Test
    fun forgettingTheDriveEmptiesTheLedgerSoEveryPhotoIsAskedAboutAgain() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        run.run(request())
        advanceUntilIdle()
        uploader.handedOff.clear()
        dedupeCalls.clear()

        run.forget()

        assertEquals(null, ledger.row("a"))
        assertEquals(0, run.status.value.backedUpCount)
        assertFalse(ledger.isInitialBackupDone())
        run.run(request())
        advanceUntilIdle()
        assertEquals(setOf(idOf("a"), idOf("b")), dedupeCalls.flatten().toSet())
        assertEquals(setOf("a", "b"), uploader.handedOff.toSet())
    }

    @Test
    fun aFailedDedupeUploadsNothingAndRetriesLater() = runTest {
        dedupeFailure = IllegalStateException("server down")
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())

        assertTrue(uploader.handedOff.isEmpty())
        val row = ledger.row("a")!!
        assertEquals(BackupState.Hashed.code, row.state)
        assertEquals(1, row.attempts)
        assertTrue(row.nextAttemptAt > now)
    }

    @Test
    fun anOutageDuringDedupeCostsNoAttemptAndStopsChecking() = runTest {
        dedupeFailure = NetworkException(IOException("no route to host"))
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())

        assertTrue(uploader.handedOff.isEmpty())
        assertEquals(1, dedupeCalls.size)
        val rows = listOf("a", "b", "c").map { ledger.row(it)!! }
        assertTrue(rows.all { it.attempts == 0L })
        val checked = dedupeCalls.single().toSet()
        assertTrue(rows.filter { idOf(it.deviceAssetId) in checked }.all { it.nextAttemptAt > now })
    }

    @Test
    fun aServerErrorDuringDedupeCostsNoAttempt() = runTest {
        dedupeFailure = ServerException(503, null, null)
        source.next = fullListing(asset("a"))
        val (run, _) = newRun(uploader())

        run.run(request())

        val row = ledger.row("a")!!
        assertEquals(BackupState.Hashed.code, row.state)
        assertEquals(0, row.attempts)
        assertTrue(row.nextAttemptAt > now)
    }

    @Test
    fun bytesChangedBeforeEncryptingGoBackToNew() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        uploader.result = { HandOffResult.ChangedUnderUs }
        val (run, _) = newRun(uploader)

        run.run(request())

        val row = ledger.row("a")!!
        assertEquals(BackupState.New.code, row.state)
        assertEquals("changed while backing up", row.lastError)
    }

    @Test
    fun anOutboxDropGoesBackToHashedSoThePhotoIsNotLost() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        uploader.sendsComplete = false
        val (run, results) = newRun(uploader)
        backgroundScope.launch {
            results.unsettled.collect { pending ->
                pending.forEach { eventBus.emit(BackendEvent.OutboxEvent.OutboxItemDropped(PhotobaseProtocol.DriveAlias, it, 1, "retries exhausted")) }
            }
        }

        run.run(request())
        advanceUntilIdle()

        val row = ledger.row("a")!!
        assertEquals(BackupState.Hashed.code, row.state)
        assertEquals("retries exhausted", row.lastError)
        assertTrue(row.nextAttemptAt > now)
        assertEquals(0, ledger.counts().done)
        assertFalse(ledger.isInitialBackupDone())
    }

    @Test
    fun anOutageWhileHandingAPhotoOffCostsNoAttempt() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        // A photo on a zero-knowledge drive is locked only after its key is read from the server.
        uploader.result = { throw NetworkException(IOException("no route to host")) }
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        val row = ledger.row("a")!!
        assertEquals(0L, row.attempts)
        assertTrue(row.nextAttemptAt > now)
    }

    @Test
    fun aKeyReadTheServerRefusesCountsAnAttemptAndAServerErrorDoesNot() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        uploader.result = {
            val answer = if (it.deviceAssetId == "a") ServerException(403, null, null) else ServerException(503, null, null)
            throw ZkKeyStore.DriveKeysNotRead(answer)
        }
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(1L, ledger.row("a")!!.attempts, "a refusal won't clear by waiting")
        assertEquals(0L, ledger.row("b")!!.attempts)
    }

    @Test
    fun aLocalReadErrorWhileHandingAPhotoOffStillCountsAnAttempt() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        uploader.result = { throw IOException("the asset's file is gone") }
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(1L, ledger.row("a")!!.attempts, "only the server's failures say nothing about the photo")
    }

    @Test
    fun aPermanentlyUnavailableAssetIsSkippedWithItsReason() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        uploader.result = {
            if (it.deviceAssetId == "a") throw AssetPermanentlyUnavailableException("asset gone") else HandOffResult.Queued
        }
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(BackupState.Skipped.code, state("a"))
        assertEquals("asset gone", ledger.row("a")!!.lastError)
        assertEquals(BackupState.Done.code, state("b"))
    }

    @Test
    fun losingWifiStopsTheRunAndLeavesTheRestForLater() = runTest {
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        val (run, _) = newRun(uploader())

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        assertFalse(outcome.isCompleted)
        probe.state = probe.state.copy(isUnmetered = false)
        advanceTimeBy(6.seconds)

        assertEquals(BackupRunOutcome.Paused, outcome.await())
        assertEquals(BackupPauseReason.WaitingForWifi, run.status.value.pauseReason)
        assertEquals(BackupState.New.code, state("slow"))
    }

    @Test
    fun turningBackUpLocationsBackOnStopsARunGoingWithout() = runTest {
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        probe.locationsWithheld = true
        settings = settings.copy(includeLocations = false)
        val (run, _) = newRun(uploader())

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        settings = settings.copy(includeLocations = true)
        advanceTimeBy(6.seconds)

        assertEquals(BackupRunOutcome.Paused, outcome.await())
        assertEquals(BackupPauseReason.LocationsWithheld, run.status.value.pauseReason)
        assertEquals(BackupState.New.code, state("slow"))
    }

    @Test
    fun turningBackupOffStopsARunThatIsGoing() = runTest {
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val outcome = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceTimeBy(1.seconds)
        settings = settings.copy(enabled = false)
        advanceTimeBy(6.seconds)

        assertEquals(BackupRunOutcome.Paused, outcome.await())
        assertEquals(BackupPauseReason.BackupOff, run.status.value.pauseReason)
        assertEquals(BackupState.New.code, state("slow"))
        assertTrue(uploader.handedOff.isEmpty())
    }

    @Test
    fun stopReturnsOnlyOnceTheRunHasEnded() = runTest {
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        val (run, _) = newRun(uploader())

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        run.stop()

        assertTrue(outcome.isCompleted)
        assertFalse(run.status.value.isRunning)
    }

    @Test
    fun anUploadThatFinishesBeforeTheHandOffReturnsIsStillDone() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader().apply { answersBeforeReturning = true }
        val (run, results) = newRun(uploader)
        val started = testTimeSource.markNow()

        run.run(request())

        assertEquals(BackupState.Done.code, state("a"))
        assertTrue(results.unsettled.value.isEmpty())
        assertTrue(started.elapsedNow() < 1.minutes, "waited ${started.elapsedNow()} for a verdict that had already come")
    }

    @Test
    fun aVideoThatEndedTheAppTwiceWhilePreparingWaitsForRetry() = runTest {
        source.next = fullListing(asset("photo"), asset("clip", mediaType = BackupMediaType.Video))
        repeat(2) { ledger.prepareStarting(idOf("clip")) }
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        // The app open: a background run with a photo waiting leaves videos for later.
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()
        assertEquals(listOf("photo"), uploader.handedOff)
        assertEquals(BackupState.Failed.code, state("clip"))
        assertEquals(BackupLedger.CRASHED_PREPARING, ledger.row("clip")!!.lastError)

        // Opening the app and Back up now leave it failed: the OS reruns an interrupted Back up now by itself.
        run.run(request(trigger = BackupTrigger.Foreground))
        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()
        assertEquals(listOf("photo"), uploader.handedOff)
        assertEquals(BackupState.Failed.code, state("clip"))
        assertEquals(2L, ledger.unfinishedPrepares(idOf("clip")))

        run.retryFailures()
        run.run(request())
        advanceUntilIdle()
        assertEquals(BackupState.Done.code, state("clip"))
    }

    @Test
    fun aVideoThatEndedTheAppOnceIsTriedAgainAndItsCountCleared() = runTest {
        source.next = fullListing(asset("clip", mediaType = BackupMediaType.Video))
        ledger.prepareStarting(idOf("clip"))
        val (run, _) = newRun(uploader())

        run.run(request())
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("clip"))
        assertEquals(0L, ledger.unfinishedPrepares(idOf("clip")))
    }

    @Test
    fun aCancelledPrepareIsNotCountedAsACrashEvenBeforeItStops() = runTest {
        source.next = fullListing(asset("clip", mediaType = BackupMediaType.Video))
        val uploader = uploader()
        val transcode = CompletableDeferred<Unit>()
        uploader.handOffGate = transcode
        val (run, _) = newRun(uploader)

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        assertEquals(listOf("clip"), uploader.handedOff)
        outcome.cancel()
        runCurrent()

        assertFalse(outcome.isCompleted)
        assertEquals(0L, ledger.unfinishedPrepares(idOf("clip")))
        transcode.complete(Unit)
    }

    @Test
    fun onlyVideosAreHeldAfterTheAppEndedWhilePreparingThem() = runTest {
        source.next = fullListing(asset("photo"))
        repeat(3) { ledger.prepareStarting(idOf("photo")) }
        val (run, _) = newRun(uploader())

        run.run(request())
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("photo"))
    }

    @Test
    fun aPhotosClipTranscodeIsCountedWhileItRuns() = runTest {
        source.next = fullListing(asset("live", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        var counted = -1L
        uploader.duringTranscode = { counted = ledger.unfinishedPrepares(idOf(it.deviceAssetId)) }
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(1L, counted, "a process death during the clip's transcode counts against the photo")
        assertEquals(0L, ledger.unfinishedPrepares(idOf("live")))
        assertEquals(BackupState.Done.code, state("live"))
    }

    @Test
    fun aPhotoWhoseClipEndedTheAppTwiceIsBackedUpWithoutIt() = runTest {
        source.next = fullListing(asset("live", mediaType = BackupMediaType.LivePhoto), asset("motion"))
        for (id in listOf("live", "motion")) repeat(2) { ledger.prepareStarting(idOf(id)) }
        val uploader = uploader()
        uploader.transcodes = true
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(setOf("live", "motion"), uploader.clipsHeld.toSet(), "an Android motion photo is known only once its file is read")
        assertEquals(BackupState.Done.code, state("live"), "the photo isn't lost with its clip")
        assertEquals(BackupState.Done.code, state("motion"))
        assertEquals(0L, ledger.unfinishedPrepares(idOf("live")), "a later resend tries the clip again")
    }

    @Test
    fun aPhotosClipGivesWayToAVideoBeingPreparedWithoutCountingAnAttempt() = runTest {
        source.next = fullListing(asset("video", mediaType = BackupMediaType.Video), asset("live", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        val video = CompletableDeferred<Unit>()
        // The photo's still takes long enough to make that the other worker is on the video by then.
        uploader.beforeTranscode = { if (it.deviceAssetId == "live") delay(1.seconds) }
        uploader.duringTranscode = { if (it.deviceAssetId == "video") video.await() }
        val (run, _) = newRun(uploader)

        val first = backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(2.seconds)
        assertEquals(setOf("video", "live"), uploader.handedOff.toSet(), "the other worker took the photo")
        assertEquals(0L, ledger.row("live")!!.attempts, "giving way is no failure")
        assertTrue(uploader.clipsHeld.isEmpty())
        assertEquals(0L, ledger.unfinishedPrepares(idOf("live")))

        video.complete(Unit)
        first.join()
        now += 2.minutes.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()
        assertEquals(BackupState.Done.code, state("video"))
        assertEquals(BackupState.Done.code, state("live"), "it comes back once the video is done")
    }

    @Test
    fun aVideoWaitingForAnotherIsNotCountedWhenTheAppEnds() = runTest {
        source.next = fullListing(asset("a", mediaType = BackupMediaType.Video), asset("b", mediaType = BackupMediaType.Video))
        val uploader = uploader()
        uploader.handOffGate = CompletableDeferred()
        val (run, _) = newRun(uploader)

        backgroundScope.launch { run.run(request()) }
        advanceTimeBy(1.seconds)

        assertEquals(1, uploader.handedOff.size)
        assertEquals(1L, ledger.unfinishedPrepares(idOf(uploader.handedOff.single())))
        assertEquals(0L, ledger.unfinishedPrepares(idOf(if (uploader.handedOff.single() == "a") "b" else "a")))
        uploader.handOffGate!!.complete(Unit)
    }

    @Test
    fun aRunWaitingForTheLockGivesWayToForget() = runTest {
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        val (run, _) = newRun(uploader())
        val going = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        val waiting = async { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(1.seconds)

        val forgetting = async { run.forget() }
        advanceTimeBy(10.seconds)

        assertTrue(forgetting.isCompleted, "forget waited behind the run queued before it")
        assertTrue(going.isCompleted)
        assertEquals(BackupRunOutcome.AlreadyRunning, waiting.await())
        assertEquals(null, state("slow"))
    }

    @Test
    fun losingWifiDoesNotStopARunThatMayUseMobileData() = runTest {
        settings = settings.copy(wifiOnly = false)
        hashGates["slow"] = CompletableDeferred()
        source.next = fullListing(asset("slow"))
        val (run, _) = newRun(uploader())

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        probe.state = probe.state.copy(isUnmetered = false)
        advanceTimeBy(6.seconds)

        assertFalse(outcome.isCompleted)
        hashGates.getValue("slow").complete(Unit)
        assertEquals(BackupRunOutcome.Finished, outcome.await())
    }

    @Test
    fun losingTheNetworkVideosNeedStopsTheVideoAndCarriesOnWithPhotos() = runTest {
        settings = settings.copy(wifiOnly = false, videosOnCellular = false)
        hashGates["clip"] = CompletableDeferred()
        hashGates["photo"] = CompletableDeferred()
        source.next = fullListing(asset("photo"), asset("clip", mediaType = BackupMediaType.Video))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        val outcome = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        probe.state = probe.state.copy(isUnmetered = false)
        advanceTimeBy(6.seconds)
        hashGates.getValue("photo").complete(Unit)

        outcome.await()
        assertEquals(listOf("photo"), uploader.handedOff)
        assertEquals(BackupState.New.code, state("clip"))
    }

    @Test
    fun aShortWindowSkipsAPhotoNotOnThePhoneWithoutCountingAFailure() = runTest {
        source.onlyInCloud += "cloud"
        source.next = fullListing(asset("cloud"), asset("local"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request(limit = 25.seconds, trigger = BackupTrigger.Push))

        assertEquals(listOf("local"), uploader.handedOff)
        val cloud = ledger.row("cloud")!!
        assertEquals(BackupState.New.code, cloud.state)
        assertEquals(0L, cloud.attempts)
        assertTrue(cloud.nextAttemptAt > now, "must not use up the next short window too")
    }

    @Test
    fun aPhotoOnACardThatIsOutWaitsWithoutCountingAFailureEvenWhenDownloadsAreAllowed() = runTest {
        source.onACardThatIsOut += "card"
        source.next = fullListing(asset("card"), asset("local"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        run.run(request(trigger = BackupTrigger.BackgroundProcessing))

        assertEquals(listOf("local"), uploader.handedOff)
        assertEquals(1, source.exportsAsked.count { it == "card" }, "a download brings no card back")
        val card = ledger.row("card")!!
        assertEquals(BackupState.New.code, card.state)
        assertEquals(0L, card.attempts)
        assertTrue(card.nextAttemptAt > now)
    }

    @Test
    fun aMotionPhotoGivesWayBeforeItsThumbnailsAreBuilt() = runTest {
        source.next = fullListing(asset("video", mediaType = BackupMediaType.Video), asset("live", mediaType = BackupMediaType.Image))
        val uploader = uploader()
        uploader.transcodes = true
        val video = CompletableDeferred<Unit>()
        uploader.handOffTime = { if (it.deviceAssetId == "live") 1.seconds else Duration.ZERO }
        uploader.duringTranscode = { if (it.deviceAssetId == "video") video.await() }
        val (run, _) = newRun(uploader)

        backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(2.seconds)

        assertEquals(listOf("video"), uploader.pastGiveWay, "the photo gave way before any work its clip would waste")
        assertTrue(ledger.row("live")!!.nextAttemptAt > now)
        assertEquals(0L, ledger.row("live")!!.attempts)
        video.complete(Unit)
    }

    @Test
    fun aClipThatFindsAVideoStartedSinceItsEarlyCheckGivesWay() = runTest {
        source.next = fullListing(asset("video", mediaType = BackupMediaType.Video), asset("live", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        val video = CompletableDeferred<Unit>()
        // The prepare channel hands the photo to a worker first, so it passes the early check; the video starts during its delay.
        uploader.handOffTime = { if (it.deviceAssetId == "video") 1.seconds else Duration.ZERO }
        uploader.beforeTranscode = { if (it.deviceAssetId == "live") delay(2.seconds) }
        uploader.duringTranscode = { if (it.deviceAssetId == "video") video.await() }
        val (run, _) = newRun(uploader)

        backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(3.seconds)

        assertTrue("live" in uploader.pastGiveWay)
        assertTrue(ledger.row("live")!!.nextAttemptAt > now, "the clip gave way, not waiting out the video's hand-off")
        assertEquals(0L, ledger.unfinishedPrepares(idOf("live")))
        video.complete(Unit)
    }

    @Test
    fun aLivePhotoGivesWayToAVideoBeforeItIsExported() = runTest {
        val liveHashed = CompletableDeferred<Unit>()
        hashGates["live"] = liveHashed
        source.next = fullListing(asset("video", mediaType = BackupMediaType.Video), asset("live", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        val video = CompletableDeferred<Unit>()
        uploader.duringTranscode = { if (it.deviceAssetId == "video") video.await() }
        val (run, _) = newRun(uploader)

        backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(1.seconds)
        liveHashed.complete(Unit)
        advanceTimeBy(1.seconds)

        assertEquals(listOf("video"), uploader.handedOff, "no export for a photo that gives way")
        assertTrue(ledger.row("live")!!.nextAttemptAt > now)
        video.complete(Unit)
    }

    @Test
    fun aClipWaitsForAnotherClipInsteadOfGivingWay() = runTest {
        source.next = fullListing(asset("a", mediaType = BackupMediaType.LivePhoto), asset("b", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        val firstClip = CompletableDeferred<Unit>()
        uploader.duringTranscode = { if (it.deviceAssetId == "a") firstClip.await() }
        uploader.beforeTranscode = { if (it.deviceAssetId == "b") delay(1.seconds) }
        val (run, _) = newRun(uploader)

        val going = backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(2.seconds)
        firstClip.complete(Unit)
        going.join()

        assertEquals(BackupState.Done.code, state("a"))
        assertEquals(BackupState.Done.code, state("b"), "done in the same run, not put off a minute")
        assertTrue(uploader.clipsHeld.isEmpty())
    }

    @Test
    fun aClipGivesWayAfterAMinuteBehindAClipThatHangs() = runTest {
        source.next = fullListing(asset("a", mediaType = BackupMediaType.LivePhoto), asset("b", mediaType = BackupMediaType.LivePhoto))
        val uploader = uploader()
        uploader.transcodes = true
        val hung = CompletableDeferred<Unit>()
        uploader.duringTranscode = { if (it.deviceAssetId == "a") hung.await() }
        uploader.beforeTranscode = { if (it.deviceAssetId == "b") delay(1.seconds) }
        val (run, _) = newRun(uploader)

        backgroundScope.launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(30.seconds)
        assertTrue(ledger.row("b")!!.nextAttemptAt <= now, "still waiting behind the other clip")
        advanceTimeBy(1.minutes)

        assertTrue(ledger.row("b")!!.nextAttemptAt > now, "it gave way, freeing its worker")
        assertEquals(0L, ledger.row("b")!!.attempts)
        hung.complete(Unit)
    }

    @Test
    fun aVideoThatGaveWayToAChatSendIsRetriedWithoutCountingAFailure() = runTest {
        source.next = fullListing(asset("clip"))
        val uploader = uploader()
        uploader.result = { throw id.homebase.api.video.VideoWorkYieldedException() }
        val (run, _) = newRun(uploader)

        run.run(request())

        assertTrue(uploader.markedBackground, "chat sends can only go first if backup's work is marked")
        val clip = ledger.row("clip")!!
        assertEquals(0L, clip.attempts)
        assertTrue(clip.nextAttemptAt > now)
    }

    @Test
    fun aBackgroundRunThatEndsWithAPhotoHeldForVideoWorkContinuesWhenTheHoldEnds() = runTest {
        source.next = fullListing(asset("clip"))
        val uploader = uploader()
        uploader.result = { throw id.homebase.api.video.VideoWorkYieldedException() }
        val (run, _) = newRun(uploader)

        run.run(request())
        assertEquals(listOf(1.minutes), continuationDelays)

        now += 20.seconds.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        assertEquals(1, continuationDelays.size, "in the app the controller runs again itself")

        run.run(request(trigger = BackupTrigger.Continuation))
        assertEquals(40.seconds, continuationDelays.last(), "the hold's end, not another minute")
    }

    @Test
    fun aRunThatMayDownloadFetchesWhatAShortWindowSkipped() = runTest {
        source.onlyInCloud += "cloud"
        source.next = fullListing(asset("cloud"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        run.run(request(limit = 25.seconds, trigger = BackupTrigger.Push))
        assertTrue(uploader.handedOff.isEmpty())

        run.run(request(trigger = BackupTrigger.BackgroundProcessing))

        assertEquals(listOf("cloud"), uploader.handedOff)
    }

    @Test
    fun aDayOfPausedRunsAlertsOncePerDay() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        ledger.markRan()
        probe.state = probe.state.copy(isUnmetered = false)
        val (run, _) = newRun(uploader())
        val hour = 60 * 60 * 1000L

        now += 23 * hour
        run.run(request())
        assertEquals(0, stuckAlerts)

        now += 2 * hour
        run.run(request())
        run.run(request())
        assertEquals(1, stuckAlerts)

        now += 24 * hour
        run.run(request())
        assertEquals(2, stuckAlerts)
    }

    @Test
    fun aPausedRunStartsTheClockWhenBackupHasNeverRun() = runTest {
        ledger.apply(fullListing(asset("a")), null)
        probe.state = probe.state.copy(isUnmetered = false)
        val (run, _) = newRun(uploader())

        run.run(request())

        assertEquals(0, stuckAlerts)
        assertEquals(emptyList(), ranWithWorkLeft)
    }

    @Test
    fun aRunThatDidItsWorkCountsAsRan() = runTest {
        source.next = fullListing(asset("a"))
        val (run, _) = newRun(uploader())

        run.run(request())

        assertEquals(listOf(false), ranWithWorkLeft, "nothing left, so iOS removes the stuck alert")
    }

    @Test
    fun aRunThatLeavesWorkSaysSo() = runTest {
        source.next = fullListing(asset("a"))
        dedupeFailure = IllegalStateException("bad answer")
        val (run, _) = newRun(uploader())

        run.run(request())

        assertEquals(listOf(true), ranWithWorkLeft)
    }

    @Test
    fun aBudgetStopsNewWorkAndLeavesTheRestForLater() = runTest {
        hashTime = 10.seconds
        source.next = fullListing(*List(20) { asset("a$it") }.toTypedArray())
        val (run, _) = newRun(uploader())

        val outcome = run.run(request(limit = 25.seconds))

        assertEquals(BackupRunOutcome.OutOfTime, outcome)
        val counts = ledger.counts()
        assertTrue(counts.pending > 0, "some assets must be left: $counts")
        assertFalse(ledger.isInitialBackupDone())
        assertEquals(1, continuations, "it backed some up, so another run carries on")
    }

    @Test
    fun aRunOutOfTimeThatMovedNothingDoesNotAskForAnother() = runTest {
        hashTime = 30.seconds
        source.next = fullListing(asset("a"), asset("b"))
        val (run, _) = newRun(uploader())

        assertEquals(BackupRunOutcome.OutOfTime, run.run(request(limit = 25.seconds)))

        assertEquals(0, continuations)
    }

    @Test
    fun aRunThatFinishesOrPausesDoesNotAskForAnother() = runTest {
        source.next = fullListing(asset("a"))
        val (run, _) = newRun(uploader())
        run.run(request())

        probe.state = probe.state.copy(isUnmetered = false)
        source.next = fullListing(asset("a"), asset("b"))
        run.run(request(limit = 25.seconds))

        assertEquals(0, continuations)
    }

    @Test
    fun aKilledRunResumesWithoutUploadingAnythingTwice() = runTest {
        hashTime = 1.seconds
        source.next = fullListing(*List(10) { asset("a$it", createdAtMs = it.toLong()) }.toTypedArray())
        val uploader = uploader(sendTime = 0.seconds)
        val (run, _) = newRun(uploader)

        val killed = launch { run.run(request()) }
        delay(2500)
        killed.cancel(CancellationException("process killed"))
        advanceUntilIdle()
        assertTrue(ledger.counts().pending > 0)

        run.run(request())
        advanceUntilIdle()

        assertEquals(10, ledger.counts().done)
        assertEquals(10, uploader.handedOff.toSet().size)
        assertEquals(10, uploader.handedOff.size)
    }

    @Test
    fun aSecondBackgroundRunWhileOneIsGoingDoesNothing() = runTest {
        hashTime = 10.seconds
        source.next = fullListing(asset("a"))
        val (run, _) = newRun(uploader())
        val first = launch { run.run(request()) }
        delay(1)

        assertEquals(BackupRunOutcome.AlreadyRunning, run.run(request()))

        first.join()
    }

    @Test
    fun backUpNowTakesOverFromAForegroundRun() = runTest {
        source.next = fullListing(asset("a"), asset("b"), asset("c"))
        hashTime = 10.seconds
        val uploader = uploader(sendTime = 60.seconds)
        val (run, _) = newRun(uploader)
        val foreground = async { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(1.seconds)

        val userRequested = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Superseded, foreground.await())
        assertEquals(BackupRunOutcome.Finished, userRequested.await())
        assertEquals(setOf("a", "b", "c"), uploader.handedOff.toSet())
        assertEquals(3, ledger.counts().done)
    }

    @Test
    fun aNewBackUpNowReplacesTheOneGoing() = runTest {
        source.next = fullListing(asset("a"))
        hashTime = 10.seconds
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        val first = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceTimeBy(1.seconds)

        source.next = fullListing(asset("a"), asset("b"))
        val second = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Superseded, first.await())
        assertEquals(BackupRunOutcome.Finished, second.await())
        assertEquals(setOf("a", "b"), uploader.handedOff.toSet())
    }

    @Test
    fun openingTheAppDuringABackgroundRunCarriesOnAfterIt() = runTest {
        source.next = fullListing(*List(20) { asset("a$it") }.toTypedArray())
        hashTime = 10.seconds
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        val background = async { run.run(request(limit = 25.seconds)) }
        advanceTimeBy(1.seconds)

        val foreground = async { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.OutOfTime, background.await())
        assertEquals(BackupRunOutcome.Finished, foreground.await())
        assertEquals(20, ledger.counts().done)
    }

    @Test
    fun aForegroundRunWaitingBehindBackUpNowLeavesItToBackUpNow() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        hashTime = 10.seconds
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        val background = async { run.run(request()) }
        advanceTimeBy(1.seconds)
        val foreground = async { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(1.seconds)

        val userRequested = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceUntilIdle()

        assertEquals(BackupRunOutcome.Superseded, background.await())
        assertEquals(BackupRunOutcome.Superseded, foreground.await())
        assertEquals(BackupRunOutcome.Finished, userRequested.await())
        assertEquals(2, ledger.counts().done)
    }

    @Test
    fun aSupersededRunsCallerBeingCancelledStillCancels() = runTest {
        source.next = fullListing(asset("a"))
        hashTime = 10.seconds
        val (run, _) = newRun(uploader())
        val foreground = launch { run.run(request(trigger = BackupTrigger.Foreground)) }
        advanceTimeBy(1.seconds)

        foreground.cancel()
        val userRequested = async { run.run(request(trigger = BackupTrigger.UserRequested)) }
        advanceUntilIdle()

        assertTrue(foreground.isCancelled)
        assertEquals(BackupRunOutcome.Finished, userRequested.await())
    }

    @Test
    fun aRunStopsAndSaysWhyWhenBackupCannotGo() = runTest {
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        settings = BackupSettings(enabled = false)
        assertEquals(BackupRunOutcome.Paused, run.run(request()))
        assertEquals(BackupPauseReason.BackupOff, run.status.value.pauseReason)

        settings = BackupSettings(enabled = true)
        probe.access = LibraryAccess.None
        run.run(request())
        assertEquals(BackupPauseReason.NoLibraryAccess, run.status.value.pauseReason)

        probe.access = LibraryAccess.Full
        probe.state = probe.state.copy(isUnmetered = false)
        run.run(request())
        assertEquals(BackupPauseReason.WaitingForWifi, run.status.value.pauseReason)

        probe.state = probe.state.copy(isUnmetered = true)
        storageFull = true
        run.run(request())
        assertEquals(BackupPauseReason.StorageFull, run.status.value.pauseReason)

        assertTrue(source.checkpointsSeen.isEmpty())
    }

    @Test
    fun aPhoneThatFillsUpMidRunPausesAndTheFailedWriteCostsNoAttempt() = runTest {
        val gate = CompletableDeferred<Unit>()
        hashGates["a"] = gate
        source.next = fullListing(asset("a"))
        val (run, _) = newRun(uploader())

        val outcome = async { run.run(request()) }
        runCurrent()
        probe.state = probe.state.copy(freeStorageBytes = 1024)
        gate.completeExceptionally(IllegalStateException("No space left on device"))

        assertEquals(BackupRunOutcome.Paused, outcome.await())
        assertEquals(BackupPauseReason.PhoneStorageLow, run.status.value.pauseReason)
        assertEquals(0, ledger.row("a")?.attempts)
        assertEquals(BackupState.New.code, state("a"))
    }

    @Test
    fun aHotPhoneStopsStartingWorkAndCarriesOnOnceCool() = runTest {
        source.next = fullListing(asset("a"))
        probe.state = probe.state.copy(isOverheated = true)
        val (run, _) = newRun(uploader())

        assertEquals(BackupRunOutcome.Paused, run.run(request(trigger = BackupTrigger.Foreground)))
        assertEquals(BackupPauseReason.TooHot, run.status.value.pauseReason)

        probe.state = probe.state.copy(isOverheated = false)
        assertEquals(BackupRunOutcome.Finished, run.run(request()))
        assertEquals(BackupState.Done.code, state("a"))
    }

    @Test
    fun withheldLocationsPauseBackupUntilAllowedOrNoLongerWanted() = runTest {
        source.next = fullListing(asset("a"))
        probe.locationsWithheld = true
        val (run, _) = newRun(uploader())

        assertEquals(BackupRunOutcome.Paused, run.run(request()))
        assertEquals(BackupPauseReason.LocationsWithheld, run.status.value.pauseReason)
        assertNull(state("a"), "nothing is even listed, let alone sent without its location")

        probe.locationsWithheld = false
        assertEquals(BackupRunOutcome.Finished, run.run(request()))
        assertEquals(BackupState.Done.code, state("a"))

        source.next = fullListing(asset("a"), asset("b"))
        probe.locationsWithheld = true
        settings = settings.copy(includeLocations = false)
        assertEquals(BackupRunOutcome.Finished, run.run(request()), "with the switch off, it goes without")
        assertEquals(BackupState.Done.code, state("b"))
    }

    @Test
    fun statusSaysWhenPhotoLocationsAreWithheld() = runTest {
        val (run, _) = newRun(uploader())

        run.refreshStatus()
        assertFalse(run.status.value.photoLocationsWithheld)

        probe.locationsWithheld = true
        run.refreshStatus()
        assertTrue(run.status.value.photoLocationsWithheld)

        probe.access = LibraryAccess.None
        run.refreshStatus()
        assertFalse(run.status.value.photoLocationsWithheld)
    }

    @Test
    fun statusSaysWhatVideosNoBackgroundRunTakesAreWaitingFor() = runTest {
        settings = settings.copy(wifiOnly = false, videosOnCellular = false)
        val large = DeviceAsset("large", BackupMediaType.Video, 1000, 1000, sizeBytes = MAX_BACKGROUND_VIDEO_BYTES + 1)
        val small = asset("small", mediaType = BackupMediaType.Video)
        val (run, _) = newRun(uploader())

        ledger.apply(fullListing(large), onlyNewFromMs = null)
        run.refreshStatus()
        assertEquals(HeldVideos.AppOpen, run.status.value.heldVideos)

        ledger.apply(fullListing(large, small), onlyNewFromMs = null)
        run.refreshStatus()
        assertNull(run.status.value.heldVideos)

        probe.state = probe.state.copy(isUnmetered = false)
        run.refreshStatus()
        assertEquals(HeldVideos.Wifi, run.status.value.heldVideos)

        settings = settings.copy(wifiOnly = true, videosOnCellular = true)
        run.refreshStatus()
        assertEquals(HeldVideos.Wifi, run.status.value.heldVideos)

        ledger.apply(fullListing(large, small, asset("photo")), onlyNewFromMs = null)
        run.refreshStatus()
        assertNull(run.status.value.heldVideos)
    }

    @Test
    fun statusSaysThePhotosWaitToBeTriedAgainEvenWithALargeVideoDue() = runTest {
        val large = DeviceAsset("large", BackupMediaType.Video, 1000, 1000, sizeBytes = MAX_BACKGROUND_VIDEO_BYTES + 1)
        val (run, _) = newRun(uploader())
        ledger.apply(fullListing(asset("photo"), large), onlyNewFromMs = null)

        run.refreshStatus()
        assertNull(run.status.value.retryAtMs, "the photo is due")

        ledger.recordFailure(ledger.row("photo")!!, "Invalid drive id")
        run.refreshStatus()
        assertEquals(now + 1.minutes.inWholeMilliseconds, run.status.value.retryAtMs)
        assertNull(run.status.value.heldVideos, "more than videos are left")

        ledger.apply(fullListing(asset("photo"), large, asset("small", mediaType = BackupMediaType.Video)), onlyNewFromMs = null)
        run.refreshStatus()
        assertNull(run.status.value.retryAtMs, "a background run would start on the small video")
    }

    @Test
    fun theFirstBackupGoesNewestFirstByDefault() = runTest {
        source.next = fullListing(asset("old", createdAtMs = 1), asset("new", createdAtMs = 2))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(listOf("new", "old"), uploader.handedOff)
        assertTrue(ledger.isInitialBackupDone())
    }

    @Test
    fun turnedOffTheFirstBackupGoesOldestFirstAndLaterOnesNewestFirst() = runTest {
        settings = settings.copy(newestFirst = false)
        source.next = fullListing(asset("old", createdAtMs = 1), asset("new", createdAtMs = 2))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()
        assertEquals(listOf("old", "new"), uploader.handedOff)

        uploader.handedOff.clear()
        source.next = DeviceChanges(listOf(asset("older", createdAtMs = 3), asset("newest", createdAtMs = 4)), emptyList(), emptyMap(), null)
        run.run(request())
        advanceUntilIdle()
        assertEquals(listOf("newest", "older"), uploader.handedOff)
    }

    @Test
    fun videosWaitUnlessAllowed() = runTest {
        probe.state = probe.state.copy(isCharging = false)
        source.next = fullListing(asset("photo"), asset("clip", mediaType = BackupMediaType.Video))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(listOf("photo"), uploader.handedOff)
        assertEquals(BackupState.New.code, state("clip"))
    }

    @Test
    fun aBackgroundRunLeavesALargeVideoForWhenTheAppIsOpen() = runTest {
        val large = DeviceAsset("large", BackupMediaType.Video, 1000, 1000, sizeBytes = MAX_BACKGROUND_VIDEO_BYTES + 1)
        source.next = fullListing(asset("clip", mediaType = BackupMediaType.Video), large)
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()
        assertEquals(listOf("clip"), uploader.handedOff)
        assertEquals(BackupState.New.code, state("large"))

        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()
        assertEquals(BackupState.Done.code, state("large"))
    }

    @Test
    fun aBackgroundRunTakesAVideoOnlyAsTheFirstThingItPrepares() = runTest {
        source.next = fullListing(asset("photo"), asset("clip", mediaType = BackupMediaType.Video), asset("clip2", mediaType = BackupMediaType.Video))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()
        assertEquals(listOf("photo"), uploader.handedOff)
        assertEquals(1, continuations, "the videos left behind come in a run of their own")

        run.run(request())
        advanceUntilIdle()
        assertEquals(2, uploader.handedOff.size, "one video, then the run leaves the other")

        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()
        assertEquals(setOf("photo", "clip", "clip2"), uploader.handedOff.toSet())
    }

    @Test
    fun aBackgroundRunLearnsAVideosSizeByHashingIt() = runTest {
        source.next = fullListing(DeviceAsset("clip", BackupMediaType.Video, 1000, 1000, sizeBytes = null))
        val (run, _) = newRun(uploader())

        run.run(request())
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("clip"))
    }

    @Test
    fun aBackgroundRunHashesOnlyTheOneVideoItTakes() = runTest {
        source.next = fullListing(*List(5) { asset("v$it", mediaType = BackupMediaType.Video) }.toTypedArray())
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(1, uploader.handedOff.size)
        assertEquals(4, (0 until 5).count { ledger.row("v$it")!!.state == BackupState.New.code }, "never read")
        assertEquals(1, continuations)
    }

    @Test
    fun backUpNowTakesALargeVideo() = runTest {
        source.next = fullListing(DeviceAsset("large", BackupMediaType.Video, 1000, 1000, sizeBytes = MAX_BACKGROUND_VIDEO_BYTES + 1))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request(trigger = BackupTrigger.UserRequested))
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("large"))
    }

    @Test
    fun aRowWhoseSendVanishedIsSettledByDedupe() = runTest {
        val id = idOf("a")
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)
        ledger.markQueued("a")
        existing += id
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)
        now += 2.minutes.inWholeMilliseconds

        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        // The backoff of the vanished send keeps it out of this run; the next one settles it.
        now += 2.minutes.inWholeMilliseconds
        run.run(request(trigger = BackupTrigger.Foreground))
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("a"))
        assertTrue(uploader.handedOff.isEmpty())
    }

    @Test
    fun aDeadOutboxStopsTheRunFromEncryptingTheWholeLibrary() = runTest {
        source.next = fullListing(*List(30) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        val (run, _) = newRun(uploader)

        val outcome = run.run(request())

        assertEquals(BackupRunOutcome.Finished, outcome)
        assertEquals(MAX_OUTBOX_HANDED_OFF, uploader.handedOff.size, "two sending and two ready, none over while being prepared")
    }

    @Test
    fun photosStillBeingPreparedCountAgainstTheLimit() = runTest {
        source.next = fullListing(*List(20) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        // Odd, and slow to hand off: both prepare workers ask for room with two in and one place left.
        uploader.maxHandedOff = 3
        uploader.handOffTime = { 1.seconds }
        val (run, _) = newRun(uploader)

        run.run(request())

        assertEquals(uploader.maxHandedOff, uploader.handedOff.size)
    }

    @Test
    fun aWorkerWaitsForTheOtherWorkersPlaceRatherThanEndTheRun() = runTest {
        val earlier = List(MAX_OUTBOX_HANDED_OFF - 1) { asset("old$it") }
        source.next = fullListing(*earlier.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        newRun(uploader).first.run(request())
        assertEquals(earlier.size, ledger.rowsInOutbox().size)

        // A new process: its results know nothing of the rows still with the Outbox, so only the other worker's place blocks.
        uploader.sendsComplete = true
        uploader.stillSending = true
        uploader.handOffTime = { 1.seconds }
        val later = List(6) { asset("new$it") }
        source.next = fullListing(*(earlier + later).toTypedArray())
        newRun(uploader).first.run(request())

        assertEquals(later.map { BackupState.Done.code }, later.map { state(it.id) })
    }

    @Test
    fun aWorkerWaitsOutTheOtherWorkersLongTranscode() = runTest {
        val earlier = List(MAX_OUTBOX_HANDED_OFF - 1) { asset("old$it") }
        source.next = fullListing(*earlier.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        newRun(uploader).first.run(request())

        // Nothing moves while a video transcodes: only the other worker's place coming back ends the wait.
        uploader.sendsComplete = true
        uploader.stillSending = true
        uploader.handOffTime = { if (it.mediaType == BackupMediaType.Video.code) 5.minutes else Duration.ZERO }
        val videos = List(3) { asset("v$it", mediaType = BackupMediaType.Video) }
        source.next = fullListing(*(earlier + videos).toTypedArray())
        newRun(uploader).first.run(request(trigger = BackupTrigger.Foreground))

        assertEquals(videos.map { BackupState.Done.code }, videos.map { state(it.id) })
    }

    @Test
    fun aVideoBeingPreparedHoldsNoPhotosPlace() = runTest {
        val room = UploadRoom()
        val onePlace: suspend (Int) -> Boolean = { preparing -> preparing < 1 }

        assertNull(room.take(isVideo = true, onePlace))
        assertNull(room.take(isVideo = false, onePlace))
        assertEquals(1, room.take(isVideo = false, onePlace))
        room.release(isVideo = false)
        assertNull(room.take(isVideo = false, onePlace))
    }

    @Test
    fun rowsTheOutboxIsBackingOffDoNotStopNewUploads() = runTest {
        val first = List(MAX_OUTBOX_HANDED_OFF) { asset("a$it") }
        source.next = fullListing(*first.toTypedArray())
        val uploader = uploader()
        uploader.sendsFail = true
        val (run, _) = newRun(uploader)
        run.run(request())
        advanceUntilIdle()
        assertEquals(MAX_OUTBOX_HANDED_OFF, ledger.rowsInOutbox().size)

        uploader.sendsFail = false
        uploader.stillSending = true
        source.next = fullListing(*(first + asset("b")).toTypedArray())
        run.run(request())
        advanceUntilIdle()

        assertEquals(BackupState.Done.code, state("b"))
    }

    @Test
    fun anOutboxFailingEverySendStillStopsAtTwiceTheLimit() = runTest {
        source.next = fullListing(*List(30) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.sendsFail = true
        val (run, _) = newRun(uploader)

        run.run(request())
        advanceUntilIdle()

        assertEquals(uploader.maxHandedOff * 2, uploader.handedOff.size)
    }

    @Test
    fun aSendThatOutlivesTheProcessIsNotWaitedFor() = runTest {
        source.next = fullListing(*List(10) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        uploader.outlivesProcess = true
        uploader.maxHandedOff = 4
        uploader.result = { HandOffResult.Sending(taskId = 7) }
        val (run, results) = newRun(uploader)

        val started = testTimeSource.markNow()
        val outcome = run.run(request())

        assertEquals(BackupRunOutcome.Finished, outcome)
        assertEquals(Duration.ZERO, started.elapsedNow())
        assertTrue(results.unsettled.value.isEmpty())
        val counts = ledger.counts()
        assertEquals(4L, counts.uploading, "a batch, not the library: $counts")
        assertEquals(7, ledger.rowsInOutbox().first().uploadTaskId)
    }

    @Test
    fun aForegroundRunKeepsGoingAsSessionUploadsLand() = runTest {
        source.next = fullListing(*List(10) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.outlivesProcess = true
        uploader.maxHandedOff = 4
        uploader.result = { row ->
            backgroundScope.launch {
                delay(1.seconds)
                ledger.onOutboxCompleted(Uuid.parse(row.uniqueId!!))
            }
            HandOffResult.Sending(taskId = 7)
        }
        val (run, _) = newRun(uploader)

        run.run(request(trigger = BackupTrigger.Foreground))

        assertEquals(10, uploader.handedOff.size)
        assertEquals(10, ledger.counts().done)
        assertTrue(ledger.isInitialBackupDone())
    }

    @Test
    fun aForegroundRunStopsWhenTheSessionGoesQuiet() = runTest {
        source.next = fullListing(*List(10) { asset("a$it") }.toTypedArray())
        val uploader = uploader()
        uploader.outlivesProcess = true
        uploader.maxHandedOff = 4
        uploader.result = { HandOffResult.Sending(taskId = 7) }
        val (run, _) = newRun(uploader)

        assertEquals(BackupRunOutcome.Finished, run.run(request(trigger = BackupTrigger.Foreground)))

        assertEquals(4, uploader.handedOff.size)
        assertFalse(ledger.isInitialBackupDone())
    }

    @Test
    fun uploadsStillWithTheSessionAreNotASuccessYet() = runTest {
        source.next = fullListing(asset("a"), asset("b"))
        val uploader = uploader()
        uploader.outlivesProcess = true
        uploader.result = { HandOffResult.Sending(taskId = 7) }
        val (run, _) = newRun(uploader)

        run.run(request())

        assertEquals(2, ledger.counts().uploading)
        assertFalse(ledger.isInitialBackupDone())
    }

    @Test
    fun aRowHandedToTheSessionSaysSoEvenIfTheRunIsCancelled() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        uploader.outlivesProcess = true
        val (run, _) = newRun(uploader)
        val going = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { run.run(request(trigger = BackupTrigger.Foreground)) }
        uploader.result = {
            going.cancel()
            HandOffResult.Sending(taskId = 7)
        }

        going.start()
        going.join()

        assertEquals(BackupState.Uploading.code, state("a"))
    }

    @Test
    fun videosKeepTheOutboxLimitWhenTheSessionTakesMore() = runTest {
        source.next = fullListing(*List(20) { asset("v$it", mediaType = BackupMediaType.Video) }.toTypedArray())
        val uploader = uploader()
        uploader.sendsComplete = false
        uploader.outlivesProcess = true
        uploader.maxHandedOff = 50
        val (run, _) = newRun(uploader)

        run.run(request(trigger = BackupTrigger.Foreground))

        assertEquals(MAX_OUTBOX_HANDED_OFF, uploader.handedOff.size)
    }

    @Test
    fun theOutboxIsKickedForWhatWasHandedOff() = runTest {
        source.next = fullListing(asset("a"))
        val uploader = uploader()
        val (run, _) = newRun(uploader)

        run.run(request())

        assertTrue(uploader.kicks > 0)
    }

    @Test
    fun otherDrivesEventsAreIgnored() = runTest {
        val id = idOf("a")
        ledger.apply(fullListing(asset("a")), null)
        ledger.markHashed("a", "ff", id, 10)
        ledger.markQueued("a")
        val results = BackupOutboxResults(ledger, eventBus, PhotobaseProtocol.DriveAlias, backgroundScope)
        results.start()
        advanceUntilIdle()

        eventBus.emit(BackendEvent.OutboxEvent.ItemCompleted(Uuid.random(), id))
        advanceUntilIdle()

        assertEquals(BackupState.Queued.code, state("a"))
    }
}

internal object NoFiles : FileOperationsProvider {
    override fun openFileInput(path: String): InputProvider = error("not used")
    override suspend fun readFileBytes(path: String): ByteArray = error("not used")
    override fun deleteTempFile(path: String): Boolean = true
    override fun getCacheDirectory(): String = error("not used")
    override fun getFileSize(path: String): Long = error("not used")
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
    override suspend fun writeStream(path: String, data: Flow<ByteArray>) = error("not used")
}
