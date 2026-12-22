package id.homebase.core.ui.navigation

import androidx.compose.material3.Text
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import id.homebase.core.ui.screens.settings.AppsPage
import id.homebase.core.ui.screens.settings.route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@OptIn(ExperimentalTestApi::class)
class TabNavigationTest {

    private fun ComposeUiTest.host(settingsAsDialog: Boolean = false): NavHostController {
        lateinit var nav: NavHostController
        setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Route.ChatList) {
                composable<Route.ChatList> { Text("chats") }
                composable<Route.Feed> { Text("feed") }
                composable<Route.Moments> { Text("moments") }
                composable<Route.MomentDetail> { Text("moment") }
                composable<Route.Vault> { Text("vault") }
                composable<Route.AppSettings> { Text("app settings") }
                composable<Route.Location> { Text("location") }
                composable<Route.ContactBook> { Text("contacts") }
                composable<Route.Home> { Text("home") }
                composable<Route.WebDrop> { Text("webdrop") }
                composable<Route.ProfileCard> { Text("card") }
                composable<Route.MomentCompose> { Text("moment composer") }
                composable<Route.MomentAudience> { Text("moment audience") }
                composable<Route.PostCompose> { Text("post composer") }
                if (settingsAsDialog) {
                    dialog<Route.Settings> { Text("settings") }
                } else {
                    composable<Route.Settings> { Text("settings") }
                }
            }
        }
        waitForIdle()
        return nav
    }

    private fun ComposeUiTest.act(block: () -> Unit) {
        runOnIdle(block)
        waitForIdle()
    }

    private fun NavHostController.stack(): List<String> = currentBackStack.value
        .filter { it.destination !is NavGraph }
        .map { it.destination.route.orEmpty().substringBefore('/').substringBefore('?') }

    // C1: an add-on opened from Settings used to save Settings into the tab it was opened over.
    @Test
    fun settings_is_not_restored_when_its_tab_is_reselected() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Moments) }
        act { nav.navigate(Route.Settings) }
        act { nav.openApp(Route.Location) }
        assertEquals(listOf("conversation", "location"), nav.stack())

        act { nav.openApp(Route.Moments) }
        assertEquals(listOf("conversation", "moments"), nav.stack())
    }

    // C1 / desktop N3: the Settings pane is a dialog there, and must not come back either.
    @Test
    fun settings_pane_is_not_restored_when_its_tab_is_reselected() = runComposeUiTest {
        val nav = host(settingsAsDialog = true)
        act { nav.openApp(Route.Moments) }
        act { nav.navigate(Route.Settings) }
        act { nav.openApp(Route.Vault) }
        assertEquals(listOf("conversation", "vault"), nav.stack())

        act { nav.openApp(Route.Moments) }
        assertEquals(listOf("conversation", "moments"), nav.stack())
    }

    // An app without a bar item is a tab too: Back from it goes to Chats.
    @Test
    fun every_app_opens_as_a_tab() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Home) }
        act { nav.openApp(Route.Vault) }
        assertEquals(listOf("conversation", "vault"), nav.stack())
        assertEquals("vault", nav.currentBackStack.value.currentTabRoot()?.destination?.route)

        act { nav.popBackStack() }
        assertEquals(listOf("conversation"), nav.stack())
    }

    @Test
    fun webdrop_opens_as_a_tab() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Home) }
        act { nav.openApp(Route.WebDrop) }
        assertEquals(listOf("conversation", "webdrop"), nav.stack())
    }

    // C6: a double tap on a launcher tile must not stack two copies.
    @Test
    fun opening_an_app_twice_keeps_one_copy() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Home) }
        act { nav.openApp(Route.Vault) }
        act { nav.openApp(Route.Vault) }
        assertEquals(listOf("conversation", "vault"), nav.stack())
    }

    // Tapping the app on screen leaves it as it is: its entry, and so its scroll position, isn't rebuilt.
    @Test
    fun opening_the_app_on_screen_keeps_its_entry() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Vault) }
        val shown = nav.currentBackStackEntry
        act { nav.openApp(Route.Vault) }
        assertSame(shown, nav.currentBackStackEntry)
    }

    // An app keeps its root across a switch away and back.
    @Test
    fun a_tab_keeps_its_root_across_switches() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Vault) }
        act { nav.openApp(Route.Moments) }
        act { nav.openApp(Route.Vault) }
        assertEquals(listOf("conversation", "vault"), nav.stack())
    }

    // Leaving an add-on for a conversation goes through the Chats tab, not a pop that discards it.
    @Test
    fun switching_to_chats_from_an_add_on_keeps_chats_at_the_root() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Vault) }
        act { nav.navigate(AppsPage.Vault.route) }
        act { nav.openApp(Route.ChatList) }
        assertEquals(listOf("conversation"), nav.stack())

        act { nav.openApp(Route.Vault) }
        assertEquals(listOf("conversation", "vault"), nav.stack())
    }

    // Notification into a moment: Moments under the detail, whatever tab was showing.
    @Test
    fun moment_notification_lands_on_moments_under_the_detail() = runComposeUiTest {
        val nav = host()
        act { nav.openApp(Route.Home) }
        act { nav.openApp(Route.WebDrop) }
        act {
            nav.openApp(Route.Moments)
            nav.navigate(Route.MomentDetail(momentId = "m"))
        }
        assertEquals(listOf("conversation", "moments", "moment-detail"), nav.stack())

        act { nav.openApp(Route.Home) }
        assertEquals(listOf("conversation", "home"), nav.stack())
    }

    // A share started on the card opens its composer over the card: Back, or posting, returns to it.
    @Test
    fun an_in_app_share_opens_its_composer_over_the_screen_it_came_from() = runComposeUiTest {
        val nav = host()
        act { nav.navigate(Route.ProfileCard()) }
        act { nav.openComposer(Route.Moments, Route.MomentCompose, overCurrent = true) }
        assertEquals(listOf("conversation", "profile-card", "moment-compose"), nav.stack())
        act { nav.popBackStack() }
        assertEquals(listOf("conversation", "profile-card"), nav.stack())

        act { nav.openComposer(Route.Moments, Route.MomentCompose, overCurrent = true) }
        act { nav.navigate(Route.MomentAudience) }
        act { nav.closeMomentComposer() }
        assertEquals(listOf("conversation", "profile-card"), nav.stack())

        act { nav.openComposer(Route.Feed, Route.PostCompose(fromShare = true), overCurrent = true) }
        assertEquals(listOf("conversation", "profile-card", "post_compose"), nav.stack())
        act { nav.popBackStack() }
        assertEquals(listOf("conversation", "profile-card"), nav.stack())
    }

    // A share from another app replaces what was showing with the composer's app.
    @Test
    fun a_share_from_another_app_opens_its_composer_over_its_app() = runComposeUiTest {
        val nav = host()
        act { nav.navigate(Route.ProfileCard()) }
        act { nav.openComposer(Route.Moments, Route.MomentCompose, overCurrent = false) }
        assertEquals(listOf("conversation", "moments", "moment-compose"), nav.stack())
        act { nav.navigate(Route.MomentAudience) }
        act { nav.closeMomentComposer() }
        assertEquals(listOf("conversation", "moments"), nav.stack())
    }
}
