package id.homebase.photobase.ui

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.image.MediaQuality
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupController
import id.homebase.photobase.backup.testDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val signedIn = object : MiniAppSignIn {
        override val needsSetUp = MutableStateFlow(false)
        override val token = MutableStateFlow<String?>("photos-token")
        override fun press(action: suspend () -> Unit) = Unit
        override fun withdraw() = Unit
        override val failed = MutableStateFlow(false)
        override fun signInAgain() = Unit
    }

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
            config = getPhotobasePermissionExtensionConfig(),
            autoCheck = false,
        )
    }

    private fun TestScope.newInstall(): Pair<PhotobaseSetupViewModel, PhotoBackupController> {
        val controller = backupController(db, triggers, backgroundScope)
        controller.update { it.copy(qualityUnconfirmed = true) }
        runCurrent()
        triggers.armed.clear()
        val viewModel = PhotobaseSetupViewModel(MiniAppGate(permissions, signedIn, backgroundScope), backup = controller)
        runCurrent()
        return viewModel to controller
    }

    @Test
    fun continueConfirmsTheQualitiesAndTurnsBackupOnInOneChange() = runTest {
        val (viewModel, controller) = newInstall()

        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        val change = triggers.armed.single()
        assertTrue(change.enabled)
        assertFalse(change.qualityUnconfirmed)
        assertEquals(change, controller.settings.value)
        assertNotNull(db.outbox.selectByUniqueId(PhotobaseProtocol.BackupPushTagId), "off to on scheduled the push")
    }

    @Test
    fun continueAsksForTheLibrary() = runTest {
        val (viewModel, _) = newInstall()
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }

        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        assertEquals(1, requests.size)
    }

    @Test
    fun aDoubleTapOnContinueWritesAndAsksOnce() = runTest {
        val (viewModel, _) = newInstall()
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }

        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        assertEquals(1, triggers.armed.size)
        assertEquals(1, requests.size)
    }

    @Test
    fun aPickQueuedBeforeContinueKeepsBothAndDoesNotBringTheScreenBack() = runTest {
        val (viewModel, controller) = newInstall()
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }

        viewModel.onAction(PhotobaseSetupUiAction.SetPhotoQuality(MediaQuality.STANDARD))
        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()
        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        assertEquals(MediaQuality.STANDARD, controller.settings.value.photoQuality)
        assertTrue(controller.settings.value.enabled)
        assertFalse(viewModel.uiState.value.qualityUnconfirmed)
        assertEquals(1, requests.size)
    }

    @Test
    fun continueTurnsBackupOnAgainAfterAReinstall() = runTest {
        val controller = backupController(db, triggers, backgroundScope)
        controller.update { it.copy(qualityUnconfirmed = true, enabled = false) }
        runCurrent()
        val viewModel = PhotobaseSetupViewModel(MiniAppGate(permissions, signedIn, backgroundScope), backup = controller)
        val requests = mutableListOf<Unit>()
        backgroundScope.launch { viewModel.libraryAccessRequests.collect { requests += it } }
        runCurrent()

        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        assertTrue(controller.settings.value.enabled)
        assertFalse(controller.settings.value.qualityUnconfirmed)
        assertEquals(1, requests.size)
    }

    @Test
    fun theBackupSwitchAfterContinueAsksWhenTurnedBackOn() = runTest {
        val (setup, controller) = newInstall()
        setup.onAction(PhotobaseSetupUiAction.QualityConfirmed)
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
