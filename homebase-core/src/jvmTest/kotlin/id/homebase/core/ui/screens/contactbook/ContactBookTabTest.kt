package id.homebase.core.ui.screens.contactbook

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppBrowser
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppGateHost
import id.homebase.chat.miniapp.MiniAppScreens
import id.homebase.core.TestMiniAppSignIn
import id.homebase.core.config.CONTACTS_MINI_APP
import id.homebase.core.config.getContactsAppPermissionExtensionConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.AfterTest
import kotlin.test.Test

// Contacts not set up: its own tabs show its set-up screen, the Calls tab (Chat's) its call log.
@OptIn(ExperimentalTestApi::class)
class ContactBookTabTest {
    private val http = HttpClient(MockEngine { error("Contacts has no sign-in to check") })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val check = ExtendPermissionViewModel(
        SecurityContextProvider(http, CredentialsManager()), CredentialsManager(), EventBus(), getContactsAppPermissionExtensionConfig(),
        autoCheck = false, recheckOnAuthorizationFailure = false, showsDialog = false,
    )
    private val gate = MiniAppGate(check, TestMiniAppSignIn(), scope)
    private val browser = object : MiniAppBrowser {
        override val blockedUrl: String? = null
        override fun open(url: String) = Unit
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        check.viewModelScope.cancel()
        http.close()
    }

    private fun shown(tab: ContactTab, text: String, notText: String) = runComposeUiTest {
        setContent {
            val nav = rememberNavController()
            MiniAppScreens(nav, gateOf = { gate }) {
                NavHost(nav, startDestination = "contacts") {
                    composable("contacts") {
                        ContactBookTab(tab, contactsGate = { content ->
                            MiniAppGateHost(gate, CONTACTS_MINI_APP.label, browser, setUp = { Text("Set up Contacts") }) { content() }
                        }) { Text("Tab content") }
                    }
                }
            }
        }

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText(notText).assertCountEquals(0)
    }

    @Test
    fun theCallsTabShowsTheCallLog() = shown(ContactTab.CALLS, "Tab content", notText = "Set up Contacts")

    @Test
    fun aContactsTabShowsContactsSetUp() = shown(ContactTab.KNOWN, "Set up Contacts", notText = "Tab content")
}
