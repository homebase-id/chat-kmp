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
import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import kotlin.time.Duration.Companion.seconds

class PhotoBackupControllerTest {
    private val db = testDatabase()
    private val source = FakeSource()
    private val triggers = RecordingTriggers()

    @AfterTest
    fun close() = db.close()

    private val configUploads = mutableListOf<UploadFileRequest>()
    private var configSaveFailure: Exception? = null
    private var configReads = 0
    private var scheduleLists = 0
    private val credentials = CredentialsManager()
    private lateinit var settingsStore: BackupSettingsStore

    private fun TestScope.controller(scope: CoroutineScope = backgroundScope): PhotoBackupController {
        val eventBus = EventBus()
        val ledger = BackupLedger(db.deviceBackup) { 1_000 }
        val store = BackupSettingsStore(db)
        val results = BackupOutboxResults(ledger, eventBus, PhotobaseProtocol.DriveAlias, backgroundScope)
        val uploader = FakeUploader(eventBus, backgroundScope)
        val run = PhotoBackupRun(
            settings = { store.settings.value },
            ledger = ledger,
            source = source,
            hasher = AssetHasher(HashedExports(source, NoFileOps), NoFileOps),
            dedupe = { OnServer(emptySet()) },
            uploader = uploader,
            results = results,
            probe = FakeProbe(),
            auth = { true },
            scheduler = triggers,
            isStorageFull = { false },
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
    fun openingTheAppDoesNotListTheWholeLibrary() {
        assertFalse(BackupRunRequest(BackupTrigger.Foreground, BackupBudget(null)).findDeletions)
        assertTrue(BackupRunRequest(BackupTrigger.Periodic, BackupBudget(null)).findDeletions)
        assertTrue(BackupRunRequest(BackupTrigger.UserRequested, BackupBudget(null)).findDeletions)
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

    private class RunStarts : LogWriter() {
        val triggers = mutableListOf<String>()

        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            Regex("^start trigger=(\\w+)").find(message)?.let { triggers += it.groupValues[1] }
        }
    }

    // The controller's scope is the test's backgroundScope, which advanceUntilIdle doesn't wait for.
    private fun TestScope.settle() {
        advanceTimeBy(1.seconds)
        runCurrent()
    }

    private fun onMainWithRunStarts(block: suspend TestScope.(RunStarts) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val writers = Logger.config.logWriterList
        val starts = RunStarts()
        Logger.addLogWriter(starts)
        try {
            block(starts)
        } finally {
            Logger.setLogWriters(writers)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun theOpenAppRunsWhatThePlatformWontTakeOver() = onMainWithRunStarts { starts ->
        val controller = controller()
        enable(controller)
        controller.onAppForeground()
        settle()

        controller.backUpNow()
        settle()
        assertTrue("UserRequested" !in starts.triggers, "the platform took this one")

        triggers.takesUserRuns = false
        controller.backUpNow()
        settle()
        assertEquals("UserRequested", starts.triggers.last())
    }

    @Test
    fun leavingTheAppCutsTheUsersRunAndHandsTheRestToTheBackground() = onMainWithRunStarts { starts ->
        val controller = controller()
        enable(controller)
        controller.onAppForeground()
        settle()
        BackupLedger(db.deviceBackup) { 1_000 }.apply(fullListing(asset("a")), null)
        source.gate = CompletableDeferred()
        triggers.takesUserRuns = false
        controller.backUpNow()
        settle()
        assertEquals("UserRequested", starts.triggers.last())
        val scans = source.checkpointsSeen.size

        controller.onAppBackground()
        source.gate = null
        settle()

        assertEquals(1, triggers.continuations)
        assertEquals(scans, source.checkpointsSeen.size, "the cut run doesn't go on")
    }

    @Test
    fun aUserRunCutByLeavingRunsAgainAsTheUsersOnReturn() = onMainWithRunStarts { starts ->
        val controller = controller()
        enable(controller)
        controller.onAppForeground()
        settle()
        source.gate = CompletableDeferred()
        triggers.takesUserRuns = false
        controller.backUpNow()
        settle()
        controller.onAppBackground()
        source.gate = null
        settle()

        controller.onAppForeground()
        settle()
        assertEquals("UserRequested", starts.triggers.last())

        controller.onAppBackground()
        controller.onAppForeground()
        settle()
        assertEquals("Foreground", starts.triggers.last(), "a finished user run isn't run again")
    }

    @Test
    fun backUpNowAfterLeavingTheAppHandsItToTheBackground() = onMainWithRunStarts { starts ->
        val controller = controller()
        enable(controller)
        BackupLedger(db.deviceBackup) { 1_000 }.apply(fullListing(asset("a")), null)
        triggers.takesUserRuns = false

        controller.backUpNow()
        settle()

        assertTrue("UserRequested" !in starts.triggers)
        assertEquals(1, triggers.continuations)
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
    fun aProcessStartLeavesTriggersAloneWhenBackupIsOff() = runTest {
        controller().onProcessStart()

        assertTrue(triggers.armed.isEmpty())
    }
}

private object NoFileOps : id.homebase.api.file.FileOperationsProvider {
    override fun openFileInput(path: String) = error("not used")
    override suspend fun readFileBytes(path: String): ByteArray = error("not used")
    override fun deleteTempFile(path: String) = true
    override fun getCacheDirectory() = error("not used")
    override fun getFileSize(path: String) = error("not used")
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
    override suspend fun writeStream(path: String, data: kotlinx.coroutines.flow.Flow<ByteArray>) = error("not used")
}
