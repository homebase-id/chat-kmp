package id.homebase.photobase.ui

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupControllerWithoutRun
import id.homebase.photobase.backup.testDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhotobaseSetupViewModelTest {
    private val db = testDatabase()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    private fun permissions(): ExtendPermissionViewModel {
        val credentials = CredentialsManager()
        return ExtendPermissionViewModel(
            securityContextProvider = SecurityContextProvider(
                HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
                credentials,
            ),
            credentialsManager = credentials,
            eventBus = EventBus(),
            config = PermissionExtensionConfig(
                appId = "photos",
                appName = "Photos",
                drives = emptyList(),
                permissions = emptyList(),
                returnUrl = { "" },
                requester = "photos",
            ),
            autoCheck = false,
        )
    }

    @Test
    fun confirmingQualityAtInstallMeansTheBackupSwitchWontAsk() = runTest {
        val controller = backupControllerWithoutRun(db, RecordingTriggers(), backgroundScope)
        controller.update { it.copy(qualityUnconfirmed = true) }
        runCurrent()
        val viewModel = PhotobaseSetupViewModel(permissions(), backup = controller)

        viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed)
        runCurrent()

        assertTrue(controller.settings.value.qualityConfirmed)
        assertFalse(controller.settings.value.qualityUnconfirmed)
    }
}
