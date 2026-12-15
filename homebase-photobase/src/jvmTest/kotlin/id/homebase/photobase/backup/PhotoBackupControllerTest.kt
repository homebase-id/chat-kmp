package id.homebase.photobase.backup

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.notifications.ScheduledPushNotificationProvider
import id.homebase.api.sync.database.OutboxSync
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseConfigFile
import id.homebase.photobase.PhotobaseRecord
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PhotoBackupControllerTest {
    private val db = testDatabase()
    private val source = FakeSource()
    private val triggers = RecordingTriggers()
    private val probe = FakeProbe()

    @AfterTest
    fun close() = db.close()

    private val configUploads = mutableListOf<UploadFileRequest>()
    private var configSaveFailure: Exception? = null
    private var configReads = 0
    private var photosSignedIn = true
    private var scheduleLists = 0
    private val credentials = CredentialsManager()
    private lateinit var settingsStore: BackupSettingsStore
    private lateinit var uploader: FakeUploader
    private lateinit var ledger: BackupLedger

    private fun TestScope.controller(scope: CoroutineScope = backgroundScope): PhotoBackupController {
        val eventBus = EventBus()
        ledger = BackupLedger(db.deviceBackup) { 1_000 + testScheduler.currentTime }
        val store = BackupSettingsStore(db)
        val results = BackupOutboxResults(ledger, eventBus, PhotobaseProtocol.DriveAlias, backgroundScope)
        uploader = FakeUploader(eventBus, backgroundScope)
        val run = PhotoBackupRun(
            settings = { store.settings.value },
            ledger = ledger,
            source = source,
            hasher = AssetHasher(HashedExports(source, NoFileOps), NoFileOps),
            dedupe = { OnServer(emptySet()) },
            uploader = uploader,
            results = results,
            probe = probe,
            auth = { true },
            scheduler = triggers,
            isStorageFull = { false },
            drive = object : BackupDrive {
                override val notReady: BackupPauseReason? = null
                override suspend fun notReadyNow(): BackupPauseReason? = null
                override val signedIn get() = photosSignedIn
            },
        )
        val push = BackupPushSchedule(
            ScheduledPushNotificationProvider(
                HttpClient(MockEngine {
                    scheduleLists++
                    respondError(HttpStatusCode.InternalServerError)
                }),
                credentials,
            ),
            OutboxSync(db, OfflineUploader, eventBus, backgroundScope).also { it.setOnline(false) },
        ) { 1_000 }
        val configFile = PhotobaseConfigFile(
            PhotobaseRecord(
                getFileHeaderByUid = { _, _ ->
                    configReads++
                    null
                },
                uploadFile = { request ->
                    configSaveFailure?.let { throw it }
                    configUploads += request
                },
                updateFileByUniqueId = { error("nothing to update") },
                softDelete = { _, _ -> error("nothing to delete") },
            ),
        )
        settingsStore = store
        return PhotoBackupController(run, store, push, configFile, results, triggers, scope, testScheduler.timeSource)
    }

    private fun testCredentials() = ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 }))

    private suspend fun pushRow() = db.outbox.selectByUniqueId(PhotobaseProtocol.BackupPushTagId)

    private suspend fun TestScope.enable(controller: PhotoBackupController) {
        controller.update { it.copy(enabled = true) }
        runCurrent()
    }

    @Test
    fun aWakeIsPassedOnOnlyWhenBackupIsOnAndThereIsTime() = runTest {
        val controller = controller()

        controller.onWake(20.seconds)
        assertTrue(triggers.wakes.isEmpty(), "backup is off")

        enable(controller)
        controller.onWake(1.seconds)
        assertTrue(triggers.wakes.isEmpty(), "too little of the wake is left")

        controller.onWake(20.seconds)
        assertEquals(listOf(20.seconds), triggers.wakes)
    }

    @Test
    fun turningBackupOnSchedulesThePushAndOffCancelsIt() = runTest {
        val controller = controller()

        enable(controller)
        assertNotNull(pushRow())
        assertEquals(id.homebase.api.client.notifications.ScheduledPushOutboxUploader.SchedulePush, pushRow()!!.uploadType)

        controller.update { it.copy(enabled = false) }
        runCurrent()
        assertEquals(id.homebase.api.client.notifications.ScheduledPushOutboxUploader.CancelPush, pushRow()!!.uploadType)
        assertFalse(triggers.armed.last().enabled)
    }

    private suspend fun TestScope.scheduleChecksDuring(controller: PhotoBackupController, trigger: BackupTrigger): Int {
        configReads = 0
        controller.runFromBackground(BackupRunRequest(trigger, BackupBudget(null)))
        runCurrent()
        return configReads
    }

    @Test
    fun aBackgroundRunChecksTheScheduleAnotherPhoneMayHaveCancelled() = runTest {
        val controller = controller()
        enable(controller)

        assertEquals(1, scheduleChecksDuring(controller, BackupTrigger.Periodic))
        assertEquals(1, scheduleChecksDuring(controller, BackupTrigger.BackgroundRefresh))
    }

    @Test
    fun withoutPhotosSignInTheScheduleIsNotAskedFor() = runTest {
        val controller = controller()
        enable(controller)
        photosSignedIn = false

        assertEquals(0, scheduleChecksDuring(controller, BackupTrigger.Periodic))
    }

    @Test
    fun aPushOrNewPhotoDoesNotCheckTheSchedule() = runTest {
        val controller = controller()
        enable(controller)

        assertEquals(0, scheduleChecksDuring(controller, BackupTrigger.Push))
        assertEquals(0, scheduleChecksDuring(controller, BackupTrigger.MediaChanged))
    }

    @Test
    fun aBackgroundRunLeavesTheScheduleAloneWhenBackupIsOff() = runTest {
        val controller = controller()

        assertEquals(0, scheduleChecksDuring(controller, BackupTrigger.Periodic))
    }

    @Test
    fun theFirstOpeningWaitsBeforeItsRunEvenWhenSignInRestartsItAndLaterReturnsDoNot() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            val scans = { source.checkpointsSeen.size }
            val before = scans()

            controller.onAppForeground(runAfter = 10.seconds)
            runCurrent()
            controller.onPostAuthenticated()
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(before, scans(), "a sign-in during the wait must not start the run early")

            advanceTimeBy(6.seconds)
            runCurrent()
            val afterFirst = scans()
            assertTrue(afterFirst > before, "the run starts once the wait is over")

            controller.onAppBackground()
            controller.onAppForeground(runAfter = 10.seconds)
            runCurrent()
            assertTrue(scans() > afterFirst, "coming back later doesn't wait")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun loosenedNetworkSettingsStartARunWhileTheAppIsOpenAndTightenedOnesDoNot() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            probe.state = probe.state.copy(isUnmetered = false)
            val controller = controller()
            enable(controller)
            controller.onAppForeground()
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(BackupPauseReason.WaitingForWifi, controller.status!!.value.pauseReason)
            val scans = { source.checkpointsSeen.size }

            val paused = scans()
            controller.update { it.copy(wifiOnly = false) }
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(scans() > paused, "Wi-Fi only off starts a run on mobile data")

            val beforeVideos = scans()
            controller.update { it.copy(videosOnCellular = true) }
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(scans() > beforeVideos, "Videos on cellular on starts a run for the videos left out")

            val beforeTightening = scans()
            controller.update { it.copy(videosOnCellular = false) }
            controller.update { it.copy(wifiOnly = true) }
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(beforeTightening, scans(), "tightening starts nothing")

            controller.onAppBackground()
            controller.update { it.copy(wifiOnly = false) }
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(beforeTightening, scans(), "nothing starts in the app once it's left")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aLoosenedSettingDuringARunGetsARunOnceThatOneEndsOnMobileDataButNotOnWifi() = runTest {
        for (onWifi in listOf(false, true)) {
            assertEquals(!onWifi, runsAfterLooseningDuringARun(onWifi = onWifi) > 0, "on Wi-Fi: $onWifi")
        }
    }

    @Test
    fun forgettingTheDriveDropsARerunQueuedBehindARunGoing() = runTest {
        assertEquals(0, runsAfterLooseningDuringARun(onWifi = false) { it.forgetDrive() })
    }

    /** Scans after a run going ends, once Videos on cellular was turned on during it and [then] ran. */
    @Test
    fun aPermissionGrantedDuringARunGetsOneMoreRunOnceItEnds() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            runCurrent()
            val scan = CompletableDeferred<Unit>().also { source.scanGate = it }
            controller.onAppForeground()
            runCurrent()
            assertTrue(controller.status!!.value.isRunning)
            val during = source.checkpointsSeen.size

            controller.onPermissionChanged()
            runCurrent()
            scan.complete(Unit)
            source.scanGate = null
            advanceTimeBy(30.seconds)
            runCurrent()
            assertTrue(source.checkpointsSeen.size > during, "the run after the grant reads the new access")
            controller.onAppBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun TestScope.runsAfterLooseningDuringARun(
        onWifi: Boolean,
        then: suspend (PhotoBackupController) -> Unit = {},
    ): Int {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            probe.state = probe.state.copy(isUnmetered = onWifi)
            val controller = controller()
            settingsStore.update { it.copy(wifiOnly = false) }
            enable(controller)
            val scan = CompletableDeferred<Unit>().also { source.scanGate = it }
            controller.onAppForeground()
            runCurrent()
            assertTrue(controller.status!!.value.isRunning, "the setting must change while a run is going")
            val during = source.checkpointsSeen.size

            controller.update { it.copy(videosOnCellular = true) }
            runCurrent()
            assertEquals(during, source.checkpointsSeen.size, "the run going isn't interrupted")
            then(controller)
            runCurrent()

            scan.complete(Unit)
            source.scanGate = null
            advanceTimeBy(30.seconds)
            runCurrent()
            controller.onAppBackground()
            return source.checkpointsSeen.size - during
        } finally {
            Dispatchers.resetMain()
        }
    }

    private val recheck = 5.seconds

    private fun runMainTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            body()
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** The app is open and its run paused for [reason]. */
    private suspend fun TestScope.pausedInTheApp(reason: BackupPauseReason): PhotoBackupController {
        probe.state = probe.state.withPause(reason)
        val controller = controller()
        enable(controller)
        BackupLedger(db.deviceBackup) { 1_000 }.apply(fullListing(asset("a")), null)
        source.next = fullListing(asset("a"))
        controller.onAppForeground()
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(reason, controller.status!!.value.pauseReason)
        return controller
    }

    private fun DeviceState.withPause(reason: BackupPauseReason): DeviceState = when (reason) {
        BackupPauseReason.WaitingForWifi -> copy(hasNetwork = true, isUnmetered = false)
        BackupPauseReason.NoNetwork -> copy(hasNetwork = false, isUnmetered = false)
        BackupPauseReason.TooHot -> copy(isOverheated = true)
        BackupPauseReason.PhoneStorageLow -> copy(freeStorageBytes = 1)
        else -> FakeProbe().state
    }

    private val scans get() = source.checkpointsSeen.size

    private fun TestScope.after(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun theOpenAppBacksUpAgainOnceAPauseThatEndsByItselfHasEnded() = runMainTest {
        for (reason in listOf(BackupPauseReason.WaitingForWifi, BackupPauseReason.NoNetwork, BackupPauseReason.TooHot, BackupPauseReason.PhoneStorageLow)) {
            val controller = pausedInTheApp(reason)
            val paused = scans
            after(30.seconds)
            assertEquals(paused, scans, "$reason: nothing runs while it holds")

            probe.state = FakeProbe().state
            after(recheck * 2)
            assertTrue(scans > paused, "$reason: backs up again with no return to the app or button")
            assertEquals(null, controller.status!!.value.pauseReason, "$reason")
            controller.onAppBackground()
            after(1.seconds)
        }
    }

    @Test
    fun aGainThatLastsOneCheckStartsNothing() = runMainTest {
        pausedInTheApp(BackupPauseReason.TooHot)
        val paused = scans
        probe.state = FakeProbe().state
        after(recheck)
        probe.state = probe.state.withPause(BackupPauseReason.TooHot)
        after(recheck * 3)
        assertEquals(paused, scans)
    }

    @Test
    fun afterLeavingTheAppNothingWaitsInIt() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        controller.onAppBackground()
        val paused = scans
        probe.state = FakeProbe().state
        after(1.minutes)
        assertEquals(paused, scans)
    }

    @Test
    fun aDriveKeyDuringAWaitRunsAtOnce() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        val paused = scans
        probe.state = FakeProbe().state
        controller.onDriveKeyArrived()
        after(1.seconds)
        assertTrue(scans > paused)
    }

    @Test
    fun aBackUpNowDuringAWaitLeavesNothingWaitingOnceTheAppIsLeft() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        triggers.takesUserRuns = false
        controller.backUpNow()
        after(1.seconds)
        controller.onAppBackground()
        val paused = scans
        probe.state = FakeProbe().state
        after(1.minutes)
        assertEquals(paused, scans)
    }

    @Test
    fun aBackUpNowThatPausesInTheAppWaitsItOutToo() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.WaitingForWifi)
        triggers.takesUserRuns = false
        controller.backUpNow()
        after(1.seconds)
        val paused = scans
        probe.state = FakeProbe().state
        after(recheck * 2)
        assertTrue(scans > paused)
    }

    @Test
    fun aPlatformsBackUpNowReturnsOnAPauseAndTheOpenAppWaits() = runMainTest {
        val controller = controller()
        enable(controller)
        controller.onAppForeground()
        after(1.seconds)
        probe.state = probe.state.withPause(BackupPauseReason.WaitingForWifi)
        controller.backUpNow()
        val task = async { triggers.userRunInApp!!() }
        runCurrent()
        assertTrue(task.isCompleted, "the platform's task ends on the pause")
        val paused = scans

        probe.state = FakeProbe().state
        after(recheck * 2)
        assertTrue(scans > paused)
    }

    @Test
    fun aBackgroundRunPausedWhileTheAppIsOpenIsWaitedOutByTheApp() = runMainTest {
        val controller = controller()
        enable(controller)
        controller.onAppForeground()
        after(1.seconds)
        probe.state = probe.state.withPause(BackupPauseReason.TooHot)
        controller.runFromBackground(BackupRunRequest(BackupTrigger.BackgroundProcessing, BackupBudget(1.minutes, testTimeSource)))
        runCurrent()
        val paused = scans

        probe.state = FakeProbe().state
        after(recheck * 2)
        assertTrue(scans > paused)
    }

    @Test
    fun aRunThatGoesThroughEndsTheWatchSoItStartsNoExtraRun() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        probe.state = FakeProbe().state
        controller.onDriveKeyArrived()
        after(1.seconds)
        val afterKey = scans
        after(1.minutes)
        assertEquals(afterKey, scans)
    }

    @Test
    fun logoutDuringAWaitLeavesNothingWaiting() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        controller.onBeforeLogout()
        val paused = scans
        probe.state = FakeProbe().state
        after(1.minutes)
        assertEquals(paused, scans)
    }

    @Test
    fun aReasonAnotherRunWritesDoesntChangeWhatTheAppWaitsFor() = runMainTest {
        val controller = pausedInTheApp(BackupPauseReason.TooHot)
        settingsStore.update { it.copy(chargingOnly = true) }
        probe.state = probe.state.copy(isCharging = false)
        controller.runFromBackground(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(1.minutes, testTimeSource)))
        assertEquals(BackupPauseReason.TooHot, controller.status!!.value.pauseReason)
        val paused = scans

        probe.state = probe.state.copy(isOverheated = false)
        after(recheck * 2)
        assertTrue(scans > paused)
    }

    @Test
    fun backUpNowReplacingTheFirstOpeningsJobDoesTheRescanItOwed() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.rescans = true
            triggers.takesUserRuns = false
            val controller = controller()
            enable(controller)
            runCurrent()
            controller.runFromBackground(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(null)))
            controller.onAppForeground(runAfter = 10.seconds)
            runCurrent()
            val before = source.checkpointsSeen.size
            controller.backUpNow()
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(source.checkpointsSeen.size > before, "Back up now ran")
            assertTrue(source.checkpointsSeen.last().isEmpty(), "and rescanned the whole library, as the replaced job owed")
            controller.onAppBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aRescanOwedSurvivesABackUpNowCutBeforeItsScan() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.rescans = true
            triggers.takesUserRuns = false
            val controller = controller()
            enable(controller)
            runCurrent()
            controller.runFromBackground(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(null)))
            controller.onAppForeground(runAfter = 10.seconds)
            runCurrent()
            source.scanGate = CompletableDeferred()
            controller.backUpNow()
            runCurrent()
            source.scanGate = null
            controller.backUpNow()
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(source.checkpointsSeen.last().isEmpty(), "the second Back up now still rescans the whole library")
            controller.onAppBackground()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backUpNowDuringTheFirstOpeningsDelayLeavesNothingToRunAfterLeaving() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            runCurrent()
            triggers.takesUserRuns = false
            controller.onAppForeground(runAfter = 10.seconds)
            runCurrent()
            controller.backUpNow()
            advanceTimeBy(1.seconds)
            runCurrent()
            controller.onAppBackground()
            runCurrent()
            val left = source.checkpointsSeen.size
            advanceTimeBy(1.minutes)
            runCurrent()
            assertEquals(left, source.checkpointsSeen.size, "the first opening's run doesn't wake after the app is left")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aPermissionAnswerRunsBackupOnlyWhileTheAppIsInTheForeground() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            controller.onAppForeground()
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            val scans = { source.checkpointsSeen.size }

            val inForeground = scans()
            controller.onPermissionChanged()
            runCurrent()
            assertTrue(scans() > inForeground, "a grant in the foreground runs the backup it was paused for")

            advanceTimeBy(10.seconds)
            runCurrent()
            controller.onAppBackground()
            val inBackground = scans()
            controller.onPermissionChanged()
            runCurrent()
            assertEquals(inBackground, scans(), "an answer after leaving the app must not start a foreground run")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun changingWhatGetsBackedUpStartsABackupAndOtherSettingsDoNot() = runTest {
        val controller = controller()
        enable(controller)
        val runsBefore = triggers.userRuns

        controller.update { it.copy(wifiOnly = !it.wifiOnly) }
        runCurrent()
        assertEquals(runsBefore, triggers.userRuns)

        controller.update { it.copy(albumIds = setOf("album")) }
        runCurrent()
        assertEquals(runsBefore + 1, triggers.userRuns)

        controller.update { it.copy(onlyNewFromMs = 5L) }
        runCurrent()
        assertEquals(runsBefore + 2, triggers.userRuns)
    }

    @Test
    fun aChatPushIsIgnoredOnAPlatformWithOtherWakeUps() = runTest {
        val controller = controller()
        enable(controller)

        controller.onWake(20.seconds, isBackupPush = false)

        assertTrue(triggers.wakes.isEmpty())
    }

    @Test
    fun aChatPushWakesBackupAtMostOnceWithinTheGap() = runTest {
        triggers.otherPushes = true
        val controller = controller()
        enable(controller)

        controller.onWake(20.seconds, isBackupPush = false)
        controller.onWake(20.seconds, isBackupPush = false)
        assertEquals(1, triggers.wakes.size)

        controller.onWake(20.seconds, isBackupPush = true)
        assertEquals(2, triggers.wakes.size, "a backup push always counts")
    }

    @Test
    fun aForcedLogoutStillStopsLocalWorkAndLeavesTheServerAlone() = runTest {
        val controller = controller()
        enable(controller)
        credentials.setActiveCredentials(testCredentials())
        val listedBefore = scheduleLists

        // Real time: the request runs off the test clock, which would run out the cancel's timeout first.
        withContext(Dispatchers.Default) { controller.onBeforeLogout(hasSession = false) }

        assertFalse(triggers.armed.last().enabled)
        assertEquals(listedBefore, scheduleLists)
    }

    @Test
    fun aNormalLogoutAlsoAsksTheServerToCancel() = runTest {
        val controller = controller()
        enable(controller)
        credentials.setActiveCredentials(testCredentials())
        val listedBefore = scheduleLists

        // Real time: the request runs off the test clock, which would run out the cancel's timeout first.
        withContext(Dispatchers.Default) { controller.onBeforeLogout(hasSession = true) }

        assertEquals(listedBefore + 1, scheduleLists)
    }

    @Test
    fun aChangedIntervalIsSavedForEveryDeviceWithoutCreatingASchedule() = runTest {
        val controller = controller()

        controller.setPushInterval(2.hours.inWholeMilliseconds)

        assertEquals(PhotobaseProtocol.ConfigUniqueId, configUploads.single().metadata.appData.uniqueId)
        assertEquals(2.hours.inWholeMilliseconds, settingsStore.settings.value.pushIntervalMs)
        assertNull(pushRow(), "backup is off here, and no phone's job exists to correct")
    }

    @Test
    fun aFailedSaveKeepsTheOldInterval() = runTest {
        // Supervised like the real scope: backgroundScope would fail the test on the child's exception.
        val controller = controller(CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        val before = settingsStore.settings.value.pushIntervalMs
        configSaveFailure = IllegalStateException("offline")

        assertFailsWith<IllegalStateException> { controller.setPushInterval(2.hours.inWholeMilliseconds) }

        assertEquals(before, settingsStore.settings.value.pushIntervalMs)
    }

    @Test
    fun aDisabledBackupDoesNotScheduleAnything() = runTest {
        val controller = controller()

        controller.update { it.copy(wifiOnly = false) }
        runCurrent()

        assertNull(pushRow())
    }

    private suspend fun TestScope.checkpointSeenByForegroundRunAfterAWake(): Map<String, String> {
        val controller = controller()
        enable(controller)
        controller.runFromBackground(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(null)))
        controller.onAppForeground()
        advanceTimeBy(1.seconds)
        return source.checkpointsSeen.last()
    }

    // This test's hasher reads no files, so the photo starts hashed.
    private suspend fun hashedPhoto(id: String) {
        source.next = fullListing(asset(id))
        ledger.apply(fullListing(asset(id)), null)
        ledger.markHashed(id, "hash-$id", kotlin.uuid.Uuid.random(), 10)
    }

    private fun givesWayOnce() {
        var gaveWay = false
        uploader.result = {
            if (gaveWay) HandOffResult.Queued else {
                gaveWay = true
                throw id.homebase.api.video.VideoWorkYieldedException()
            }
        }
    }

    @Test
    fun inTheAppAPhotoHeldForVideoWorkIsSentWhenItsHoldEnds() = runTest {
        val controller = controller()
        enable(controller)
        hashedPhoto("live")
        givesWayOnce()

        controller.onAppForeground()
        advanceTimeBy(30.seconds)
        assertEquals(BackupState.Hashed.code, ledger.row("live")?.state, "held for a minute")
        advanceTimeBy(40.seconds)

        assertEquals(BackupState.Done.code, ledger.row("live")?.state)
        assertTrue(triggers.continuationDelays.isEmpty(), "the app runs again itself")
    }

    @Test
    fun theHeldPhotoOf2790GoesWithinAMinuteThoughTheContinuationWasDroppedAndTheAppsRunFoundNothingDue() = runTest {
        val controller = controller()
        enable(controller)
        hashedPhoto("live")
        givesWayOnce()

        // The background run that held it asks to go on when the hold ends; the app opening then takes the lock.
        controller.runFromBackground(BackupRunRequest(BackupTrigger.Continuation, BackupBudget(null)))
        assertEquals(listOf(60.seconds), triggers.continuationDelays)
        controller.onAppForeground()
        advanceTimeBy(5.seconds)
        assertEquals(BackupState.Hashed.code, ledger.row("live")?.state, "the app's run finds nothing due")

        advanceTimeBy(60.seconds)
        assertEquals(BackupState.Done.code, ledger.row("live")?.state)
    }

    @Test
    fun leavingTheAppWithPhotosLeftHandsThemToABackgroundRun() = runTest {
        val controller = controller()
        enable(controller)
        BackupLedger(db.deviceBackup) { 1_000 }.apply(fullListing(asset("a")), null)

        controller.onAppBackground()
        runCurrent()

        assertEquals(1, triggers.continuations)
    }

    @Test
    fun leavingTheAppWithNothingLeftArrangesNothing() = runTest {
        val controller = controller()
        enable(controller)

        controller.onAppBackground()
        runCurrent()

        assertEquals(0, triggers.continuations)
    }

    @Test
    fun theOpenAppKeepsItsCheckpointAfterAWakeByDefault() = runTest {
        assertTrue(checkpointSeenByForegroundRunAfterAWake().isNotEmpty())
    }

    @Test
    fun aPlatformThatAsksRescansTheLibraryAfterAWake() = runTest {
        triggers.rescans = true
        assertTrue(checkpointSeenByForegroundRunAfterAWake().isEmpty())
    }

    @Test
    fun theRescanAfterAWakeSurvivesTheProcessDying() = runTest {
        triggers.rescans = true
        val woken = controller()
        enable(woken)
        woken.runFromBackground(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(null)))

        val nextProcess = controller()
        nextProcess.onAppForeground()
        advanceTimeBy(1.seconds)

        assertTrue(source.checkpointsSeen.last().isEmpty())
    }

    @Test
    fun theOpenAppRunsWhatThePlatformWontTakeOver() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            controller.onAppForeground()
            advanceTimeBy(1.seconds)
            runCurrent()
            val before = source.checkpointsSeen.size

            controller.backUpNow()
            runCurrent()
            assertEquals(before, source.checkpointsSeen.size, "the platform took this one")

            triggers.takesUserRuns = false
            controller.backUpNow()
            runCurrent()
            assertEquals(before + 1, source.checkpointsSeen.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backUpNowAfterLeavingTheAppHandsItToTheBackground() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            enable(controller)
            BackupLedger(db.deviceBackup) { 1_000 }.apply(fullListing(asset("a")), null)
            triggers.takesUserRuns = false
            val before = source.checkpointsSeen.size

            controller.backUpNow()
            runCurrent()

            assertEquals(before, source.checkpointsSeen.size, "no run starts with the app left")
            assertEquals(1, triggers.continuations)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun logoutDisarmsEveryTrigger() = runTest {
        val controller = controller()
        enable(controller)

        controller.onBeforeLogout()

        assertFalse(triggers.armed.last().enabled)
    }

    @Test
    fun aProcessStartReArms() = runTest {
        val controller = controller()
        settingsStore.update { it.copy(enabled = true) }

        controller.onProcessStart()

        assertEquals(1, triggers.armed.size)
    }

    @Test
    fun aProcessStartWithdrawsAVideoHoldLeftByTheLastProcess() = runTest {
        controller().onProcessStart()
        runCurrent()

        assertEquals(1, triggers.videoKeepsStopped)
    }

    @Test
    fun aProcessStartLeavesTriggersAloneWhenBackupIsOff() = runTest {
        controller().onProcessStart()

        assertTrue(triggers.armed.isEmpty())
    }

    @Test
    fun aRefreshReportsWhatItWroteOnce() = runTest {
        val calls = mutableListOf<BackupStatus?>()
        val controller = backupController(db, triggers, backgroundScope, FakeProbe(locationsWithheld = true))

        controller.refreshStatus { calls += it }
        runCurrent()

        assertEquals(1, calls.size)
        assertEquals(true, calls.single()?.photoLocationsWithheld)
        assertEquals(controller.status?.value, calls.single())
    }

    @Test
    fun aRefreshWithNoRunOrACancelledScopeStillReportsNull() = runTest {
        val calls = mutableListOf<BackupStatus?>()
        backupController(db, triggers, backgroundScope).refreshStatus { calls += it }

        val cancelled = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).apply { cancel() }
        backupController(db, triggers, cancelled, FakeProbe()).refreshStatus { calls += it }
        runCurrent()

        assertEquals(listOf<BackupStatus?>(null, null), calls)
    }

    private val transcodes = mutableMapOf<String, CompletableDeferred<Unit>>()

    /**
     * Videos waiting in the open app's run; returns the one being transcoded and another. [slowToStop]: the transcodes
     * ignore cancel until completed, as a cancelled ffmpeg can.
     */
    private suspend fun TestScope.transcodingInApp(
        controller: PhotoBackupController,
        ids: List<String> = listOf("a", "b"),
        slowToStop: Boolean = false,
    ): Pair<String, String> {
        enable(controller)
        val videos = fullListing(*ids.mapIndexed { i, id -> asset(id, createdAtMs = 1_000L * (i + 1), mediaType = BackupMediaType.Video) }.toTypedArray())
        source.next = videos
        ledger.apply(videos, null)
        for (id in ids) {
            ledger.markHashed(id, "hash-$id", kotlin.uuid.Uuid.random(), 10)
            transcodes[id] = CompletableDeferred()
        }
        uploader.transcodes = true
        uploader.duringTranscode = {
            val transcode = transcodes.getValue(it.deviceAssetId)
            if (slowToStop) withContext(NonCancellable) { transcode.await() } else transcode.await()
        }
        controller.onAppForeground()
        advanceTimeBy(1.seconds)
        runCurrent()
        // The first run's take-back withdrew a hold the last process may have left.
        triggers.videoKeepsStopped = 0
        val first = uploader.handedOff.single()
        return first to ids.first { it != first }
    }

    private suspend fun state(id: String) = BackupState.entries.first { it.code == ledger.row(id)?.state }

    @Test
    fun leavingMidTranscodeFinishesThatVideoThenStops() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, second) = transcodingInApp(controller)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            advanceTimeBy(10.minutes)
            runCurrent()
            assertEquals(1, triggers.videoKeeps)
            assertFalse(hold.isCompleted, "the app is kept running while the video transcodes")

            transcodes.getValue(first).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(state(first) in setOf(BackupState.Queued, BackupState.Done), "the video was handed off: ${state(first)}")
            assertEquals(BackupState.Hashed, state(second), "the next video waits for a later run")
            assertTrue(hold.isCompleted)
            assertFalse(controller.status!!.value.isRunning)
            assertTrue(triggers.continuations > 0, "the rest goes to a background run")
            assertEquals(1, triggers.videoKeepsStopped, "a job still waiting for its network is withdrawn")
            controller.holdAppForVideo()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingMidTranscodeCancelsItWhereThePlatformCantKeepTheAppRunning() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            val (first, _) = transcodingInApp(controller)

            controller.onAppBackground()
            controller.holdAppForVideo()
            transcodes.getValue(first).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertEquals(1, triggers.videoKeeps)
            assertEquals(BackupState.Hashed, state(first))
            assertFalse(controller.status!!.value.isRunning)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun comingBackMidTranscodeKeepsTheRunGoingAndLetsTheHoldGo() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, second) = transcodingInApp(controller)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            runCurrent()
            controller.onAppForeground()
            runCurrent()
            assertTrue(hold.isCompleted)
            assertEquals(1, triggers.videoKeepsStopped)

            transcodes.getValue(first).complete(Unit)
            transcodes.getValue(second).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(state(second) in setOf(BackupState.Queued, BackupState.Done), "the open app's run went on: ${state(second)}")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun theOsStoppingTheHoldStopsTheRun() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, _) = transcodingInApp(controller)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            runCurrent()
            hold.cancel()
            runCurrent()
            transcodes.getValue(first).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertEquals(BackupState.Hashed, state(first))
            assertFalse(controller.status!!.value.isRunning)
            assertTrue(triggers.continuations > 0)
            assertEquals(1, triggers.videoKeepsStopped, "never started again for a run that has stopped")
            assertNull(triggers.heldVideo, "the hold is forgotten")
            assertEquals(0L, prepareStarts(first), "a stopped prepare isn't a crash")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingMidTranscodeArmsTheBackgroundRunAtOnceInCaseTheJobNeverStarts() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            transcodingInApp(controller)

            controller.onAppBackground()
            runCurrent()

            assertTrue(controller.status!!.value.isRunning, "the video is still transcoding")
            assertTrue(triggers.continuations > 0)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backUpNowsJobStartingMidTranscodeWaitsForTheVideoThenTakesOver() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, second) = transcodingInApp(controller)

            controller.onAppBackground()
            val background = backgroundScope.async {
                controller.runFromBackground(BackupRunRequest(BackupTrigger.Continuation, BackupBudget(null)))
            }
            runCurrent()
            assertFalse(background.isCompleted, "it waits rather than give way")

            transcodes.getValue(first).complete(Unit)
            transcodes.getValue(second).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(state(second) in setOf(BackupState.Queued, BackupState.Done), "the background run took the rest: ${state(second)}")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aWorkerStartingWhileHeldReturnsAtOnceAndTheHoldsEndArmsTheBackgroundAgain() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, second) = transcodingInApp(controller)

            controller.onAppBackground()
            backgroundScope.launch { controller.holdAppForVideo() }
            runCurrent()
            val armedAsLeft = triggers.continuations
            val worker = backgroundScope.async {
                controller.runFromBackground(BackupRunRequest(BackupTrigger.Continuation, BackupBudget(PhotoBackupRun.WORKER_BUDGET)))
            }
            runCurrent()
            assertTrue(worker.isCompleted, "its window isn't spent waiting")
            worker.await()
            controller.onProcessStart()
            assertEquals(0, triggers.videoKeepsStopped, "a process start in the same process keeps the hold")

            transcodes.getValue(first).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertEquals(BackupState.Hashed, state(second))
            assertTrue(triggers.continuations > armedAsLeft, "the hold's end arms the background again")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aWorkerStartingBeforeTheHoldsJobStartedStopsTheVideoAndRuns() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, _) = transcodingInApp(controller)

            controller.onAppBackground()
            runCurrent()
            val worker = backgroundScope.async {
                controller.runFromBackground(BackupRunRequest(BackupTrigger.Continuation, BackupBudget(PhotoBackupRun.WORKER_BUDGET)))
            }
            runCurrent()
            assertFalse(worker.isCompleted, "it runs rather than return")
            assertEquals(1, triggers.videoKeepsStopped, "the job that never started is withdrawn")
            assertNull(triggers.heldVideo)

            transcodes.values.forEach { it.complete(Unit) }
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(worker.isCompleted)
            assertTrue(state(first) in setOf(BackupState.Queued, BackupState.Done), "the worker's run took the video: ${state(first)}")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun comingBackWhileTheRunIsStoppingStartsAFreshOne() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (_, second) = transcodingInApp(controller, slowToStop = true)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            runCurrent()
            hold.cancel()
            runCurrent()
            assertTrue(controller.status!!.value.isRunning, "the transcode holds up the stop")

            controller.onAppForeground()
            runCurrent()
            transcodes.values.forEach { it.complete(Unit) }
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(state(second) in setOf(BackupState.Queued, BackupState.Done), "a run went on in the open app: ${state(second)}")
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun tearingDownMidTranscodeLetsTheAppGo(teardown: suspend PhotoBackupController.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            transcodingInApp(controller, slowToStop = true)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            runCurrent()
            backgroundScope.launch { controller.teardown() }
            runCurrent()

            assertTrue(hold.isCompleted, "not held up by a transcode slow to stop")
            assertEquals(1, triggers.videoKeepsStopped)
            transcodes.values.forEach { it.complete(Unit) }
            runCurrent()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun loggingOutMidTranscodeLetsTheAppGo() = tearingDownMidTranscodeLetsTheAppGo { onBeforeLogout() }

    @Test
    fun forgettingTheDriveMidTranscodeLetsTheAppGo() = tearingDownMidTranscodeLetsTheAppGo { forgetDrive() }

    @Test
    fun signingInAgainMidTranscodeLetsTheAppGo() = tearingDownMidTranscodeLetsTheAppGo { onPostAuthenticated() }

    @Test
    fun turningBackupOffMidTranscodeLetsTheAppGo() = tearingDownMidTranscodeLetsTheAppGo { update { it.copy(enabled = false) }.join() }

    private suspend fun prepareStarts(id: String) = ledger.unfinishedPrepares(kotlin.uuid.Uuid.parse(ledger.row(id)!!.uniqueId!!))

    @Test
    fun leavingMidTranscodeKeepsCountingItsPrepareWhileHeld() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            val (first, _) = transcodingInApp(controller)

            controller.onAppBackground()
            runCurrent()

            assertTrue(controller.status!!.value.isRunning, "still transcoding")
            assertEquals(1L, prepareStarts(first), "a crash while held still counts")
            assertEquals(kotlin.uuid.Uuid.parse(ledger.row(first)!!.uniqueId!!), triggers.heldVideo)

            controller.onAppForeground()
            runCurrent()
            assertNull(triggers.heldVideo, "returning ends the hold")
            assertEquals(1L, prepareStarts(first))

            transcodes.values.forEach { it.complete(Unit) }
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(0L, prepareStarts(first), "the video was handed off")
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** A video whose last two prepares never ended, the second while the app was held for it. */
    private suspend fun TestScope.videoThatStoppedTwoProcesses(controller: PhotoBackupController): kotlin.uuid.Uuid {
        enable(controller)
        val videos = fullListing(asset("a", createdAtMs = 1_000L, mediaType = BackupMediaType.Video))
        source.next = videos
        ledger.apply(videos, null)
        val id = kotlin.uuid.Uuid.random()
        ledger.markHashed("a", "hash-a", id, 10)
        repeat(2) { ledger.prepareStarting(id) }
        return id
    }

    @Test
    fun aHeldVideoWhoseProcessTheSystemEndedIsPreparedAgainAtTheNextStart() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            triggers.videoHeldWhenKilled = videoThatStoppedTwoProcesses(controller)

            controller.onProcessStart()
            controller.onAppForeground()
            advanceTimeBy(5.seconds)
            runCurrent()

            assertTrue(state("a") in setOf(BackupState.Queued, BackupState.Done), "only one crash counted: ${state("a")}")
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aBackgroundRunStartingBeforeTheProcessStartCallTakesTheHeldVideoBackFirst() = runTest {
        val controller = controller()
        triggers.videoHeldWhenKilled = videoThatStoppedTwoProcesses(controller)

        controller.runFromBackground(BackupRunRequest(BackupTrigger.Continuation, BackupBudget(null)))
        controller.onProcessStart()

        assertTrue(state("a") in setOf(BackupState.Queued, BackupState.Done), "only one crash counted: ${state("a")}")
    }

    @Test
    fun aVideoNotHeldOrThatCrashedWhileHeldKeepsItsCountAtTheNextStart() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = controller()
            videoThatStoppedTwoProcesses(controller)

            controller.onProcessStart()
            controller.onAppForeground()
            advanceTimeBy(5.seconds)
            runCurrent()

            assertEquals(BackupState.Failed, state("a"))
            assertEquals(2L, prepareStarts("a"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingStopsTheRunWhenKeepingTheAppRunningThrows() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            triggers.keepingAppFails = IllegalStateException("refused")
            val controller = controller()
            val (first, _) = transcodingInApp(controller)

            controller.onAppBackground()
            transcodes.getValue(first).complete(Unit)
            advanceTimeBy(5.seconds)
            runCurrent()

            assertEquals(BackupState.Hashed, state(first))
            assertFalse(controller.status!!.value.isRunning)
            assertTrue(triggers.continuations > 0)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingAgainWhileTheLastRunIsStoppingDoesntHoldForItsVideo() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            triggers.keepsAppForVideo = true
            val controller = controller()
            transcodingInApp(controller, slowToStop = true)

            controller.onAppBackground()
            val hold = backgroundScope.async { controller.holdAppForVideo() }
            runCurrent()
            hold.cancel()
            runCurrent()
            controller.onAppForeground()
            runCurrent()
            assertTrue(controller.status!!.value.isRunning, "the cancelled transcode is still stopping")

            controller.onAppBackground()
            runCurrent()

            assertEquals(1, triggers.videoKeeps)
            transcodes.values.forEach { it.complete(Unit) }
            runCurrent()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
