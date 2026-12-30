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
import id.homebase.core.config.HOMEPAGE_APP
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.VAULT_APP
import id.homebase.core.config.WEBDROP_APP
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.serializer

@OptIn(ExperimentalTestApi::class, InternalSerializationApi::class, ExperimentalSerializationApi::class)
class OpenAppDrivesTest {
    private val screens = mapOf(
        FEED_APP to listOf(Route.Feed, Route.PostDetail("p"), Route.PostCompose(), Route.Following),
        VAULT_APP to listOf(Route.Vault, Route.VaultEntryDetail("f", "s"), Route.VaultNoteEditor("s")),
        LOCATION_APP to listOf(
            Route.Location, Route.LocationEmergency, Route.LocationEmergencyContactAdd, Route.LocationFindDevice(), Route.LocationHistory, Route.LocationHistoryOverview,
            Route.LocationLive, Route.LocationLiveSharing, Route.LocationPeerHistory("sam.dotyou.cloud", "Sam"), Route.LocationSettings, Route.LocationShare("c"),
        ),
        EMAIL_APP to listOf(Route.Email, Route.EmailModeSwitch, Route.EmailSecrets, Route.EmailThunderbirdSetup),
        WEBDROP_APP to listOf(Route.WebDrop),
        HOMEPAGE_APP to listOf(Route.Homepage),
        PhotobaseProtocol.App to listOf(Route.Photobase, Route.PhotoBackupKeepOpen, Route.PhotoBackupStatus, Route.PhotoGalleryView("k"), Route.PhotoLibrary, Route.PhotoMomentAlbums),
    )

    @Test
    fun everyScreenOfAnAppOpensIt() = runComposeUiTest {
        val opened = mutableListOf<HomebaseApp>()
        val signedIn = mutableStateOf(true)
        lateinit var nav: NavHostController
        setContent {
            nav = rememberNavController()
            OpenAppDrives(nav, signedIn.value) { opened += it }
            NavHost(nav, startDestination = Route.ChatList) {
                composable<Route.ChatList> {}
                composable<Route.ShareContact> {}
                composable<Route.Feed> {}
                composable<Route.Vault> {}
                composable<Route.Location> {}
                composable<Route.Email> {}
                composable<Route.WebDrop> {}
                composable<Route.Homepage> {}
                composable<Route.Photobase> {}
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

    // Every other route: Chat's and Contacts' screens, Drive's (it reads the server), and those of no app, Settings' app pages among them.
    private val ofNoWaitingApp = listOf(
        Route.AppLoading::class, Route.Login::class, Route.Home::class, Route.Settings::class, Route.AppsSettings::class, Route.AppSettings::class,
        Route.ProfileAvatarEdit::class, Route.ProfileCard::class, Route.ProfileCardEditor::class, Route.ProfileCardViewer::class,
        Route.CreateConversation::class, Route.CreateConversationSelectMembers::class, Route.CreateConversationGroup::class, Route.MessageInfo::class,
        Route.ArchivedConversations::class, Route.ChatList::class, Route.ConversationSettings::class, Route.ConversationMedia::class,
        Route.GroupSettings::class, Route.GroupAddMembers::class, Route.GroupEdit::class, Route.Examples::class, Route.NotificationSettings::class,
        Route.AppearanceSettings::class, Route.Help::class, Route.DeveloperMenu::class, Route.DevScheduledPushTest::class, Route.DevCallLab::class,
        Route.StorageSettings::class, Route.AccountSettings::class, Route.MediaSettings::class, Route.KeyboardSettings::class, Route.Defragmenter::class,
        Route.Filesync::class, Route.FilesyncSetup::class, Route.FilesyncTrash::class, Route.FilesyncRecent::class, Route.OpenedFile::class,
        Route.ContactBook::class, Route.ContactBookDetail::class, Route.CircleMemberAdd::class, Route.EnrollmentCandidates::class, Route.AddContact::class,
        Route.ChatMoments::class, Route.ChatMomentDetail::class, Route.ShareContact::class, Route.Crop::class, Route.Draw::class,
    )

    @Test
    fun everyRouteIsAnAppsOrNamedHereAsNone() {
        val ofApps = appsOfScreens.values.flatten()
        val all = Route.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()
        fun names(routes: List<KClass<out Route>>) = routes.map { it.serializer().descriptor.serialName }

        assertEquals(emptyList(), (names(ofApps) + names(ofNoWaitingApp)).groupBy { it }.filterValues { it.size > 1 }.keys.toList(), "named twice")
        assertEquals(all, (names(ofApps) + names(ofNoWaitingApp)).toSet(), "a route in neither list never opens its app")
    }
}
