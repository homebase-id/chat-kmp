package id.homebase.photobase.ui

import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.photobase.backup.AlbumScope
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.BackupDeviceProbe
import id.homebase.photobase.backup.FakeProbe
import id.homebase.photobase.backup.LibraryAccess
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupController
import id.homebase.photobase.backup.testDatabase
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupSettingsViewModelTest {
    private val db = testDatabase()
    private val triggers = RecordingTriggers()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    private fun TestScope.viewModel(): Pair<BackupSettingsViewModel, PhotoBackupController> {
        val controller = backupController(db, triggers, backgroundScope)
        return BackupSettingsViewModel(controller) to controller
    }

    private fun TestScope.act(viewModel: BackupSettingsViewModel, action: BackupSettingsUiAction) {
        viewModel.onAction(action)
        runCurrent()
    }

    private class LocationGrant(val viewModel: BackupSettingsViewModel, val probe: FakeProbe, val included: List<Unit>)

    private fun TestScope.locationGrant(
        fake: FakeProbe = FakeProbe(locationsWithheld = true),
        probe: BackupDeviceProbe = fake,
    ): LocationGrant {
        val viewModel = BackupSettingsViewModel(backupController(db, triggers, supervised(), probe))
        val included = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.photoLocationsIncluded.collect { included += it } }
        runCurrent()
        assertTrue(viewModel.uiState.value.status.photoLocationsWithheld)
        return LocationGrant(viewModel, fake, included)
    }

    private val refreshFailures = mutableListOf<Throwable>()

    // As the app's supervisedScope: a failed refresh is logged, not thrown into the test.
    private fun TestScope.supervised() = CoroutineScope(
        backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]) +
            CoroutineExceptionHandler { _, t -> refreshFailures += t },
    )

    private class FailingProbe(private val probe: FakeProbe) : BackupDeviceProbe by probe {
        var fails = false
        override fun libraryAccess() = if (fails) error("probe failed") else probe.libraryAccess()
    }

    @Test
    fun grantingLocationsFromTheRowSaysSoOnce() = runTest {
        val grant = locationGrant()

        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)
        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.LocationAnswered(granted = true))
        grant.probe.access = LibraryAccess.Limited
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)

        assertEquals(LibraryAccess.Limited, grant.viewModel.uiState.value.status.libraryAccess, "a second status arrived")
        assertFalse(grant.viewModel.uiState.value.status.photoLocationsWithheld)
        assertEquals(1, grant.included.size)
    }

    @Test
    fun aDenialSaysNothingThenOrAtALaterGrantFromElsewhere() = runTest {
        val grant = locationGrant()

        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)
        act(grant.viewModel, BackupSettingsUiAction.LocationAnswered(granted = false))
        assertTrue(grant.viewModel.uiState.value.status.photoLocationsWithheld)

        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)

        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun aGrantInSystemSettingsAfterTheRowSentThereSaysSoOnReturn() = runTest {
        val grant = locationGrant()

        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)
        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.Resumed)

        assertEquals(1, grant.included.size)
    }

    @Test
    fun turningBackupOffForgetsTheRowsRequest() = runTest {
        val grant = locationGrant()
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        act(grant.viewModel, BackupSettingsUiAction.SetEnabled(false))
        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)

        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun comingBackFromSettingsWithoutAGrantEndsTheRequest() = runTest {
        val grant = locationGrant()
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        act(grant.viewModel, BackupSettingsUiAction.Resumed)
        assertFalse(grant.viewModel.uiState.value.locationRequestOpen)

        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)
        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun aFailedRefreshOnReturnEndsTheRequestWithoutCrashing() = runTest {
        val fake = FakeProbe(locationsWithheld = true)
        val probe = FailingProbe(fake)
        val grant = locationGrant(fake, probe)
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        probe.fails = true
        act(grant.viewModel, BackupSettingsUiAction.Resumed)

        assertEquals("probe failed", refreshFailures.single().message)
        assertFalse(grant.viewModel.uiState.value.locationRequestOpen)
    }

    @Test
    fun losingLibraryAccessEndsTheRequest() = runTest {
        val grant = locationGrant()
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        grant.probe.access = LibraryAccess.None
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)
        assertFalse(grant.viewModel.uiState.value.locationRequestOpen)

        grant.probe.access = LibraryAccess.Full
        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)
        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun aSecondTapWhileTheRequestIsOpenAsksOnce() = runTest {
        val grant = locationGrant()
        var requests = 0
        backgroundScope.launch { grant.viewModel.photoLocationRequests.collect { requests++ } }

        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        assertTrue(grant.viewModel.uiState.value.locationRequestOpen)
        assertEquals(1, requests)
    }

    @Test
    fun theTurnOnPromptIsNotTheRows() = runTest {
        val grant = locationGrant()
        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)

        act(grant.viewModel, BackupSettingsUiAction.SetEnabled(true))
        act(grant.viewModel, BackupSettingsUiAction.ConfirmQuality(MediaQuality.STANDARD, MediaQuality.STANDARD))
        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.LocationAnswered(granted = true))

        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun losingLibraryAccessIsNotAGrant() = runTest {
        val grant = locationGrant()

        act(grant.viewModel, BackupSettingsUiAction.IncludeLocations)
        grant.probe.access = LibraryAccess.None
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)

        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun aGrantNobodyAskedForFromTheRowSaysNothing() = runTest {
        val grant = locationGrant()

        grant.probe.locationsWithheld = false
        act(grant.viewModel, BackupSettingsUiAction.PermissionChanged)

        assertTrue(grant.included.isEmpty())
    }

    @Test
    fun anOwnerWhoNeverConfirmedQualityIsAskedInsteadOfStarting() = runTest {
        val (viewModel, controller) = viewModel()

        act(viewModel, BackupSettingsUiAction.SetEnabled(true))

        assertEquals(false, controller.settings.value.enabled)
        assertTrue(triggers.armed.isEmpty(), "nothing was written")
        val defaults = BackupSettings()
        assertEquals(SendQuality(defaults.photoQuality, defaults.videoQuality), viewModel.uiState.value.confirmQuality)
    }

    @Test
    fun startBackupWritesBothQualitiesOnAndConfirmedInOneChange() = runTest {
        val (viewModel, controller) = viewModel()
        act(viewModel, BackupSettingsUiAction.SetEnabled(true))

        act(viewModel, BackupSettingsUiAction.ConfirmQuality(MediaQuality.STANDARD, MediaQuality.ORIGINAL))

        val change = triggers.armed.single()
        assertEquals(true, change.enabled)
        assertEquals(MediaQuality.STANDARD, change.photoQuality)
        assertEquals(MediaQuality.ORIGINAL, change.videoQuality)
        assertEquals(change, controller.settings.value)
        assertNull(viewModel.uiState.value.confirmQuality)
    }

    @Test
    fun switchingOffAndOnAgainAsksAgainPresetToTheLastChoice() = runTest {
        val (viewModel, controller) = viewModel()
        act(viewModel, BackupSettingsUiAction.SetEnabled(true))
        act(viewModel, BackupSettingsUiAction.ConfirmQuality(MediaQuality.STANDARD, MediaQuality.STANDARD))
        act(viewModel, BackupSettingsUiAction.SetEnabled(false))

        act(viewModel, BackupSettingsUiAction.SetEnabled(true))

        assertEquals(false, controller.settings.value.enabled)
        assertEquals(SendQuality(MediaQuality.STANDARD, MediaQuality.STANDARD), viewModel.uiState.value.confirmQuality)
    }

    @Test
    fun aPickInTheDialogIsKeptUntilItClosesAndWritesNothing() = runTest {
        val (viewModel, controller) = viewModel()
        val picked = SendQuality(MediaQuality.STANDARD, MediaQuality.STANDARD)

        act(viewModel, BackupSettingsUiAction.ChooseQuality(picked))
        assertNull(viewModel.uiState.value.confirmQuality, "no dialog open, nothing to pick in")

        act(viewModel, BackupSettingsUiAction.SetEnabled(true))
        act(viewModel, BackupSettingsUiAction.ChooseQuality(picked))

        assertEquals(picked, viewModel.uiState.value.confirmQuality)
        assertTrue(triggers.armed.isEmpty(), "nothing was written")
        assertEquals(BackupSettings(), controller.settings.value)
    }

    @Test
    fun aSecondStartAfterTheDialogClosedWritesNothing() = runTest {
        val (viewModel, _) = viewModel()
        act(viewModel, BackupSettingsUiAction.SetEnabled(true))
        act(viewModel, BackupSettingsUiAction.ConfirmQuality(MediaQuality.STANDARD, MediaQuality.STANDARD))

        act(viewModel, BackupSettingsUiAction.ConfirmQuality(MediaQuality.HD, MediaQuality.HD))

        assertEquals(1, triggers.armed.size)
    }

    @Test
    fun cancelLeavesBackupOffAndTheQualitiesAlone() = runTest {
        val (viewModel, controller) = viewModel()
        act(viewModel, BackupSettingsUiAction.SetEnabled(true))

        act(viewModel, BackupSettingsUiAction.CancelQuality)

        assertNull(viewModel.uiState.value.confirmQuality)
        assertTrue(triggers.armed.isEmpty(), "nothing was written")
        assertEquals(BackupSettings(), controller.settings.value)
    }

    @Test
    fun switchingBackupOffTurnsItOffAtOnce() = runTest {
        val (viewModel, controller) = viewModel()
        controller.update { it.copy(enabled = true) }
        runCurrent()

        act(viewModel, BackupSettingsUiAction.SetEnabled(false))

        assertEquals(false, controller.settings.value.enabled)
        assertNull(viewModel.uiState.value.confirmQuality)
    }

    @Test
    fun aQualityChangedWhileBackupIsOnIsWrittenWithoutAsking() = runTest {
        val (viewModel, controller) = viewModel()
        controller.update { it.copy(enabled = true) }
        runCurrent()

        act(viewModel, BackupSettingsUiAction.SetPhotoQuality(MediaQuality.HD))
        act(viewModel, BackupSettingsUiAction.SetVideoQuality(MediaQuality.STANDARD))

        assertEquals(MediaQuality.HD, controller.settings.value.photoQuality)
        assertEquals(MediaQuality.STANDARD, controller.settings.value.videoQuality)
        assertEquals(true, controller.settings.value.enabled)
        assertNull(viewModel.uiState.value.confirmQuality)
    }

    @Test
    fun addingAFolderKeepsTheCameraRollBackedUpAndATapTooManyChangesNothing() = runTest {
        val (viewModel, controller) = viewModel()

        act(viewModel, BackupSettingsUiAction.AddAlbum("download"))
        act(viewModel, BackupSettingsUiAction.AddAlbum("download"))

        assertEquals(setOf(AlbumScope.CAMERA, "download"), controller.settings.value.albumIds)
    }
}
