package id.homebase.core.ui.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.homebase.api.youauth.HomebaseApp
import id.homebase.core.config.EMAIL_APP
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.VAULT_APP
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class OpenAppDrivesTest {
    private val screens = mapOf(
        FEED_APP to listOf(Route.PostDetail("p"), Route.PostCompose(), Route.Following),
        VAULT_APP to listOf(Route.VaultEntryDetail("f", "s"), Route.VaultNoteEditor("s")),
        LOCATION_APP to listOf(
            Route.LocationEmergency, Route.LocationEmergencyContactAdd, Route.LocationFindDevice(), Route.LocationHistory, Route.LocationHistoryOverview,
            Route.LocationLive, Route.LocationLiveSharing, Route.LocationPeerHistory("sam.dotyou.cloud", "Sam"), Route.LocationSettings, Route.LocationShare("c"),
        ),
        EMAIL_APP to listOf(Route.EmailModeSwitch, Route.EmailSecrets, Route.EmailThunderbirdSetup),
        PhotobaseProtocol.App to listOf(Route.PhotoBackupKeepOpen, Route.PhotoBackupStatus, Route.PhotoGalleryView("k"), Route.PhotoLibrary, Route.PhotoMomentAlbums),
    )

    @Test
    fun everyScreenWithoutAGateOpensItsApp() = runComposeUiTest {
        val opened = mutableListOf<HomebaseApp>()
        val signedIn = mutableStateOf(true)
        lateinit var nav: NavHostController
        setContent {
            nav = rememberNavController()
            OpenAppDrives(nav, signedIn.value) { opened += it }
            NavHost(nav, startDestination = Route.ChatList) {
                composable<Route.ChatList> {}
                composable<Route.ShareContact> {}
                composable<Route.PostDetail> {}
                composable<Route.PostCompose> {}
                composable<Route.Following> {}
                composable<Route.VaultEntryDetail> {}
                composable<Route.VaultNoteEditor> {}
                composable<Route.LocationEmergency> {}
                composable<Route.LocationEmergencyContactAdd> {}
                composable<Route.LocationFindDevice> {}
                composable<Route.LocationHistory> {}
                composable<Route.LocationHistoryOverview> {}
                composable<Route.LocationLive> {}
                composable<Route.LocationLiveSharing> {}
                composable<Route.LocationPeerHistory> {}
                composable<Route.LocationSettings> {}
                composable<Route.LocationShare> {}
                composable<Route.EmailModeSwitch> {}
                composable<Route.EmailSecrets> {}
                composable<Route.EmailThunderbirdSetup> {}
                composable<Route.PhotoBackupKeepOpen> {}
                composable<Route.PhotoBackupStatus> {}
                composable<Route.PhotoGalleryView> {}
                composable<Route.PhotoLibrary> {}
                composable<Route.PhotoMomentAlbums> {}
            }
        }
        waitForIdle()
        assertEquals(emptyList(), opened)

        for ((app, routes) in screens) for (route in routes) {
            runOnIdle { nav.navigate(route) }
            waitForIdle()
            assertEquals(setOf(app), opened.toSet(), "$route")
            runOnIdle { nav.popBackStack() }
            waitForIdle()
            opened.clear()
        }

        runOnIdle { nav.navigate(Route.ShareContact("c")) }
        waitForIdle()
        assertEquals(emptyList(), opened, "a chat's screen opens no app")

        signedIn.value = false
        waitForIdle()
        runOnIdle { nav.navigate(Route.PostDetail("p")) }
        waitForIdle()
        assertEquals(emptyList(), opened, "nothing before the sign-in")
        signedIn.value = true
        waitForIdle()
        assertEquals(setOf(FEED_APP), opened.toSet())
    }
}
