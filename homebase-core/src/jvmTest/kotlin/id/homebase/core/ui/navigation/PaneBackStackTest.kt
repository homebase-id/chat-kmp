package id.homebase.core.ui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PaneBackStackTest {
    @Serializable data object Home
    @Serializable data object Pane
    @Serializable data object PanePushed
    @Serializable data object PlainPushed

    private fun backStackAfter(vararg routes: Any): List<String> {
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent {
                nav = rememberNavController()
                MaterialTheme {
                    NavHost(navController = nav, startDestination = Home) {
                        composable<Home> {}
                        paneDestination<Pane>(onDismiss = { nav.popBackStack() }) {}
                        paneDestination<PanePushed>(onDismiss = { nav.popBackStack() }) {}
                        composable<PlainPushed> {}
                    }
                }
            }
            waitForIdle()
            routes.forEach { route -> runOnIdle { nav.navigate(route) } }
            waitForIdle()
        }
        return nav.currentBackStack.value
            .mapNotNull { it.destination.route?.substringAfterLast('.') }
            .filter { it in setOf("Home", "Pane", "PanePushed", "PlainPushed") }
    }

    @Test
    fun `a plain route pushed over a pane pops the pane`() {
        assertEquals(listOf("Home", "PlainPushed"), backStackAfter(Pane, PlainPushed))
    }

    @Test
    fun `a pane pushed over a pane keeps it`() {
        assertEquals(listOf("Home", "Pane", "PanePushed"), backStackAfter(Pane, PanePushed))
    }

    @Test
    fun `what the Settings pane opens is a pane`() {
        val navHost = File("src/commonMain/kotlin/id/homebase/core/ui/navigation/AppNavHost.kt").readText()
        for (route in listOf(
            "Crop", "DeveloperMenu", "DevCallLab", "DevScheduledPushTest", "Defragmenter", "EmailModeSwitch",
            // The narrow window's Settings pushes its pages instead of showing them in the sidebar.
            "AppsSettings", "AppSettings", "NotificationSettings", "AppearanceSettings", "MediaSettings", "KeyboardSettings",
            "StorageSettings", "AccountSettings", "SecuritySettings", "YourDomain", "Help", "ProfileCard", "ProfileCardEditor", "ProfileAvatarEdit",
        )) {
            assertTrue("paneDestination<Route.$route>" in navHost, route)
        }
    }
}
