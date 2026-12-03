package id.homebase.photobase.ui

import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.photobase.backup.AlbumScope
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupControllerWithoutRun
import id.homebase.photobase.backup.testDatabase
import kotlinx.coroutines.Dispatchers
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
        val controller = backupControllerWithoutRun(db, triggers, backgroundScope)
        return BackupSettingsViewModel(controller) to controller
    }

    private fun TestScope.act(viewModel: BackupSettingsViewModel, action: BackupSettingsUiAction) {
        viewModel.onAction(action)
        runCurrent()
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
