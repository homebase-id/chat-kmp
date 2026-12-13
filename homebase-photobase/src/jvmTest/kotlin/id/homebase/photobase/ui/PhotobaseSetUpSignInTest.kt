package id.homebase.photobase.ui

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.photobase.PhotobaseProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

// Photos checks its grant on its own sign-in: without one it shows onboarding, asking nothing.
class PhotobaseSetUpSignInTest {
    private val granted = """
        {
          "caller": { "odinId": "frodo.example.com", "securityLevel": "app" },
          "permissionContext": { "permissionGroups": [ { "driveGrants": [
            { "permissionedDrive": { "drive": { "alias": "${PhotobaseProtocol.DriveAlias.toHexString()}", "type": "${PhotobaseProtocol.DriveType.toHexString()}" }, "permission": "readwrite" } }
          ] } ] }
        }
    """.trimIndent()
    private val engine = MockEngine { respond(granted, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }
    private val needsSetUp = MutableStateFlow(true)
    private var notInstalled = 0

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun viewModel(): PhotobaseSetupViewModel {
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "photos-token", SecureByteArray(ByteArray(16) { 1 })))
        val permissions = ExtendPermissionViewModel(
            securityContextProvider = SecurityContextProvider(HttpClient(engine), credentials),
            credentialsManager = credentials,
            eventBus = EventBus(),
            config = getPhotobasePermissionExtensionConfig(),
            autoCheck = false,
        )
        return PhotobaseSetupViewModel(permissions, onNotInstalled = { notInstalled++ }, needsSetUp = needsSetUp)
    }

    private suspend fun PhotobaseSetupViewModel.reaches(step: PhotobaseSetupStep) =
        withTimeout(10.seconds) { uiState.first { it.step == step } }

    @Test
    fun withoutASignInItShowsOnboardingAndAsksNothing() = runBlocking<Unit> {
        val viewModel = viewModel()

        viewModel.reaches(PhotobaseSetupStep.Onboarding)

        assertEquals(0, engine.requestHistory.size)
        assertFalse(viewModel.uiState.value.checkFailed, "no check ran, so none failed")
        assertEquals(1, notInstalled, "the uninstall check asks the server whether it was taken out")
    }

    @Test
    fun aSetUpChecksTheGrantAndOpensPhotosEachTime() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.Onboarding)

        needsSetUp.value = false
        viewModel.reaches(PhotobaseSetupStep.Installed)

        needsSetUp.value = true
        viewModel.reaches(PhotobaseSetupStep.Onboarding)
        // The check answers as it did before the sign-out.
        needsSetUp.value = false
        viewModel.reaches(PhotobaseSetupStep.Installed)
    }
}
