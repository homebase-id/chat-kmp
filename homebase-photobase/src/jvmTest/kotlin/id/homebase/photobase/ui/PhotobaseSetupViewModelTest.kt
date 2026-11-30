package id.homebase.photobase.ui

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupControllerWithoutRun
import id.homebase.photobase.backup.testDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PhotobaseSetupViewModelTest {
    private val db = testDatabase()
    private val triggers = RecordingTriggers()
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
    private val permissions by lazy { permissions() }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() {
        permissions.close()
        http.close()
        Dispatchers.resetMain()
        db.close()
    }

    private fun permissions(): ExtendPermissionViewModel {
        val credentials = CredentialsManager()
        return ExtendPermissionViewModel(
            securityContextProvider = SecurityContextProvider(http, credentials),
            credentialsManager = credentials,
            eventBus = EventBus(),
            config = getPhotobasePermissionExtensionConfig { false },
            autoCheck = false,
        )
    }

    private fun TestScope.newInstall(): Pair<PhotobaseSetupViewModel, PhotoBackupController> {
        val controller = backupControllerWithoutRun(db, triggers, backgroundScope)
        controller.update { it.copy(turnOnAtInstall = true) }
        runCurrent()
        triggers.armed.clear()
        val viewModel = PhotobaseSetupViewModel(permissions, backup = controller)
        runCurrent()
        return viewModel to controller
    }

    @Test
    fun theInstallTurnsBackupOnAtTheDefaultQualities() = runTest {
        val (viewModel, controller) = newInstall()

        viewModel.turnBackupOnAfterInstall()
        runCurrent()

        val change = triggers.armed.single()
        assertTrue(change.enabled)
        assertFalse(change.turnOnAtInstall)
        assertEquals(BackupSettings().photoQuality, change.photoQuality)
        assertEquals(BackupSettings().videoQuality, change.videoQuality)
        assertEquals(change, controller.settings.value)
        assertNotNull(db.outbox.selectByUniqueId(PhotobaseProtocol.BackupPushTagId), "off to on scheduled the push")
    }

    @Test
    fun theInstallAsksForTheLibrary() = runTest {
        val (viewModel, _) = newInstall()
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }

        viewModel.turnBackupOnAfterInstall()
        runCurrent()

        assertEquals(1, requests.size)
    }

    @Test
    fun theInstallSeenTwiceWritesAndAsksOnce() = runTest {
        val (viewModel, _) = newInstall()
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }

        viewModel.turnBackupOnAfterInstall()
        viewModel.turnBackupOnAfterInstall()
        runCurrent()
        viewModel.turnBackupOnAfterInstall()
        runCurrent()

        assertEquals(1, triggers.armed.size)
        assertEquals(1, requests.size)
    }

    @Test
    fun anAlreadyInstalledPhotobaseLeavesBackupAsItIs() = runTest {
        val controller = backupControllerWithoutRun(db, triggers, backgroundScope)
        val viewModel = PhotobaseSetupViewModel(permissions, backup = controller)
        runCurrent()

        viewModel.turnBackupOnAfterInstall()
        runCurrent()

        assertFalse(controller.settings.value.enabled)
        assertTrue(triggers.armed.isEmpty())
    }

    @Test
    fun theBackupSwitchAfterTheInstallAsksWhenTurnedBackOn() = runTest {
        val (setup, controller) = newInstall()
        setup.turnBackupOnAfterInstall()
        runCurrent()
        val settings = BackupSettingsViewModel(controller)
        settings.onAction(BackupSettingsUiAction.SetEnabled(false))
        runCurrent()

        settings.onAction(BackupSettingsUiAction.SetEnabled(true))
        runCurrent()

        assertFalse(controller.settings.value.enabled)
        assertNotNull(settings.uiState.value.confirmQuality)
    }
}
