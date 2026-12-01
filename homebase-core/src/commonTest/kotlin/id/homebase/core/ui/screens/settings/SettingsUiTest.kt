package id.homebase.core.ui.screens.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.settings.ThemeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SettingsUiTest {

    /** Records which nav lambda fired, so a row wired to the wrong route fails loudly. */
    private class Routes {
        val fired = mutableListOf<String>()

        fun actions() = SettingsActions(
            onBack = { fired += "back" },
            onApps = { fired += "apps" },
            onNotifications = { fired += "notifications" },
            onAppearance = { fired += "appearance" },
            onMedia = { fired += "media" },
            onKeyboard = { fired += "keyboard" },
            onStorage = { fired += "storage" },
            onAccount = { fired += "account" },
            onHelp = { fired += "help" },
            onProfileEdit = { fired += "profileEdit" },
            onProfileAvatarEdit = { fired += "profileAvatarEdit" },
            onProfileCard = { fired += "profileCard" },
        )
    }

    // Scroll to compose the row, then fire its click action rather than tapping coordinates: the
    // app bar is pinned over the scrolling list, and a row parked under it swallows a tap.
    private fun ComposeUiTest.tapRow(tag: String) {
        onNodeWithTag("settingsList").performScrollToNode(hasTestTag(tag))
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun ComposeUiTest.settings(
        uiState: SettingsUiState = SettingsUiState(notificationStatus = NotificationVerificationStatus.OK),
        routes: Routes = Routes(),
        onAction: (SettingsUiAction) -> Unit = {},
        actions: SettingsActions = routes.actions(),
    ) {
        setContent {
            MaterialTheme {
                SettingsUi(uiState = uiState, onAction = onAction, actions = actions)
            }
        }
    }

    @Test
    fun showsTitle() = runComposeUiTest {
        settings()
        onNodeWithTag("settingsTitle").assertExists()
    }

    @Test
    fun backButtonNavigatesBack() = runComposeUiTest {
        val routes = Routes()
        settings(routes = routes)
        onNodeWithTag("settingsBackButton").performClick()
        assertEquals(listOf("back"), routes.fired)
    }

    @Test
    fun theSidebarLeadsWithGeneralAppsNotificationsAndAccount() {
        assertEquals(
            listOf(SettingsCategory.General, SettingsCategory.Apps, SettingsCategory.Notifications, SettingsCategory.Account),
            SettingsCategory.entries.take(4),
        )
    }

    /** Walks the hub top to bottom. */
    @Test
    fun everyNavigationRowReachesItsOwnRoute() = runComposeUiTest {
        val routes = Routes()
        settings(routes = routes)

        val expected = listOf(
            "appsSettingsButton" to "apps",
            "notificationsButton" to "notifications",
            "accountButton" to "account",
            "appearanceButton" to "appearance",
            "mediaButton" to "media",
            "storageButton" to "storage",
            "helpButton" to "help",
        )
        expected.forEach { (tag, route) ->
            tapRow(tag)
            assertEquals(route, routes.fired.lastOrNull(), "wrong route for $tag")
        }

        assertEquals(expected.map { it.second }, routes.fired)
    }

    @Test
    fun hubHasOneAppsRowAndNoneOfTheNineAppRows() = runComposeUiTest {
        settings()
        onNodeWithTag("settingsList").performScrollToNode(hasTestTag("appsSettingsButton"))
        onNodeWithTag("appsSettingsButton").assertExists()
        AppsSettingsRowTags.forEach { tag ->
            assertFailsWith<AssertionError>(tag) {
                onNodeWithTag("settingsList").performScrollToNode(hasTestTag(tag))
            }
        }
    }

    @Test
    fun appsRowOpensTheAppsPage() = runComposeUiTest {
        val routes = Routes()
        settings(routes = routes)
        tapRow("appsSettingsButton")
        assertEquals(listOf("apps"), routes.fired)
    }

    @Test
    fun headerOpensTheCardsScreenWhenCardsAreEnabled() = runComposeUiTest {
        val routes = Routes()
        var edited = false
        settings(routes = routes, onAction = { if (it is SettingsUiAction.ProfileInfoClicked) edited = true })
        onNodeWithTag("profileHeader").assert(
            SemanticsMatcher("click label is Your cards") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Your cards"
            },
        )
        tapRow("profileHeader")
        assertEquals(listOf("profileCard"), routes.fired)
        assertTrue(!edited)
    }

    @Test
    fun keyboardRowOpensKeyboardSettings() = runComposeUiTest {
        val routes = Routes()
        settings(routes = routes)
        tapRow("keyboardButton")
        assertEquals(listOf("keyboard"), routes.fired)
    }

    @Test
    fun securitySetupFiresAction() = runComposeUiTest {
        var fired = false
        settings(onAction = { if (it is SettingsUiAction.SecuritySetupClicked) fired = true })
        tapRow("securitySetupButton")
        assertTrue(fired)
    }

    @Test
    fun reportProblemFiresAction() = runComposeUiTest {
        var fired = false
        settings(onAction = { if (it is SettingsUiAction.ReportProblemClicked) fired = true })
        tapRow("reportProblemButton")
        assertTrue(fired)
    }

    @Test
    fun headerFallsBackToProfileEditWhileTheCardIsDarkLaunched() = runComposeUiTest {
        var fired = false
        settings(
            actions = Routes().actions().copy(onProfileCard = null),
            onAction = { if (it is SettingsUiAction.ProfileInfoClicked) fired = true },
        )
        tapRow("profileHeader")
        assertTrue(fired)
    }

    @Test
    fun avatarBadgeOpensAvatarEdit() = runComposeUiTest {
        var fired = false
        settings(onAction = { if (it is SettingsUiAction.AvatarClicked) fired = true })
        tapRow("avatarEditButton")
        assertTrue(fired)
    }

    @Test
    fun notificationRowStatesItsHealthInWords() = runComposeUiTest {
        settings(uiState = SettingsUiState(notificationStatus = NotificationVerificationStatus.OK))
        onNodeWithText("Push notifications are working").assertExists()
    }

    @Test
    fun blockedNotificationsSayWhatIsWrong() = runComposeUiTest {
        settings(
            uiState = SettingsUiState(notificationStatus = NotificationVerificationStatus.ERROR),
        )
        onNodeWithText("Push notifications aren't working").assertExists()
    }

    @Test
    fun desktopRowReportsThePermissionNotPush() = runComposeUiTest {
        settings(
            uiState = SettingsUiState(
                hasPushRegistration = false,
                notificationStatus = NotificationVerificationStatus.OK,
            ),
        )
        onNodeWithText("Notifications are on").assertExists()
    }

    @Test
    fun desktopDeniedPermissionSaysSo() = runComposeUiTest {
        settings(
            uiState = SettingsUiState(
                hasPushRegistration = false,
                notificationStatus = NotificationVerificationStatus.ERROR,
            ),
        )
        onNodeWithText("Notifications are off in system settings").assertExists()
    }

    @Test
    fun permissionDecidesTheDesktopStatus() {
        assertEquals(NotificationVerificationStatus.OK, permissionStatus(true))
        assertEquals(NotificationVerificationStatus.ERROR, permissionStatus(false))
    }

    @Test
    fun appearanceRowShowsTheCurrentTheme() = runComposeUiTest {
        settings(uiState = SettingsUiState(theme = ThemeState.Dark))
        onNodeWithText("Theme: Dark").assertExists()
    }

    /** Log out and delete account moved to Settings > Account (AccountSettingsUiTest). */
    @Test
    fun theHubHasNoLogoutOrDeleteAccount() = runComposeUiTest {
        settings()
        // Scrolling the whole list for each, since a lazy row off screen would not exist yet either
        listOf("logoutButton", "deleteAccountButton").forEach { tag ->
            assertFailsWith<AssertionError>(tag) {
                onNodeWithTag("settingsList").performScrollToNode(hasTestTag(tag))
            }
        }
    }

    @Test
    fun securitySetupStillAnnouncesThatItLeavesTheApp() = runComposeUiTest {
        settings()
        onNodeWithTag("securitySetupButton").assert(
            SemanticsMatcher("has an 'Open externally' click label") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "Open externally"
            }
        )
    }

    @Test
    fun storageRowDescribesItselfUntilTheSizeLands() = runComposeUiTest {
        settings()
        onNodeWithTag("settingsList").performScrollToNode(hasTestTag("storageButton"))
        onNodeWithText("Caches, database and media").assertExists()
    }

    @Test
    fun storageRowShowsTheSizeOnceMeasured() = runComposeUiTest {
        settings(uiState = SettingsUiState(storageUsedBytes = 1024L * 1024L * 3))
        onNodeWithTag("settingsList").performScrollToNode(hasTestTag("storageButton"))
        onNodeWithText("3.0 MB used on this device").assertExists()
    }
}
