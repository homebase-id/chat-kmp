package id.homebase.core.ui.screens.miniapp

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.miniapp.MiniAppBrowser
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppGateHost
import id.homebase.chat.miniapp.MiniAppGrant
import id.homebase.chat.miniapp.MiniAppScreens
import id.homebase.core.TestMiniAppSignIn
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.config.photosLabeledDrive
import id.homebase.resources.MR
import id.homebase.resources.permissions_reason_photos
import id.homebase.resources.photobase_label
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.AfterTest
import kotlin.test.Test

class MiniAppDeclinedBannerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val config = getPhotobasePermissionExtensionConfig()

    // Every drive and permission Photos asks for, but its own drive.
    private val http = HttpClient(
        MockEngine {
            val grants = config.drives.filter { it.alias != photosLabeledDrive.drive.alias.toString() }.joinToString(",") {
                """{ "permissionedDrive": { "drive": { "alias": "${it.alias}", "type": "${it.type}" }, "permission": "readwrite" } }"""
            }
            val keys = config.permissions.joinToString(",") { it.value.toString() }
            val context = """{ "caller": { "odinId": "frodo.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keys ] } } ] } }"""
            respond(context, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        },
    )

    @AfterTest
    fun tearDown() {
        scope.cancel()
        http.close()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theBannerAfterANoSaysWhatTheMissingDriveIsFor() {
        val credentials = CredentialsManager()
        runBlocking { credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "photos-token", SecureByteArray(ByteArray(16) { 1 }))) }
        val signIn = TestMiniAppSignIn().apply { signedIn("photos-token") }
        val gate = MiniAppGate(MiniAppGrant(SecurityContextProvider(http, credentials), credentials, EventBus(), config), signIn, scope)
        val browser = object : MiniAppBrowser {
            override val blockedUrl: String? = null
            override fun open(url: String) = Unit
        }
        val activity = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val reason = runBlocking { getString(MR.string.permissions_reason_photos) }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides activity) {
                    val nav = rememberNavController()
                    MiniAppScreens(nav, gateOf = { null }) {
                        NavHost(nav, startDestination = "photos") {
                            composable("photos") { MiniAppGateHost(gate, MR.string.photobase_label, browser, setUp = {}) { Text("gallery") } }
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { gate.state.value.asking }

            runOnIdle { gate.decline() }
            waitUntil(timeoutMillis = 5_000) { gate.state.value.declined }

            onNodeWithText(reason, substring = true).assertExists()
        }
    }
}
