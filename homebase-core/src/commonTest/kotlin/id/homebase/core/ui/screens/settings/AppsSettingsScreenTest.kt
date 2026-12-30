package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import id.homebase.core.ui.screens.feed.settings.FeedSettingsUi
import id.homebase.core.ui.screens.feed.settings.FeedSettingsUiAction
import id.homebase.core.ui.screens.feed.settings.FeedSettingsUiState
import id.homebase.core.ui.screens.filesync.settings.FilesyncSettingsUi
import id.homebase.core.ui.screens.filesync.settings.FilesyncSettingsUiAction
import id.homebase.core.ui.screens.filesync.settings.FilesyncSettingsUiState
import androidx.compose.ui.graphics.Color
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.settingsRowColor
import kotlin.test.Test
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AppsSettingsScreenTest {
    private val fired = mutableListOf<String>()
    private val actions = AppsSettingsActions(
        onBack = { fired += "back" },
        onOpenPage = { fired += it.name },
    )

    private fun ComposeUiTest.apps(screenActions: AppsSettingsActions = actions, homepageEnabled: Boolean = true) = setContent {
        MaterialTheme { AppsSettingsScreen(screenActions, homepageEnabled) }
    }

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun allElevenRowsAreThereInOrder() = runComposeUiTest {
        apps()
        assertEquals(
            listOf(
                "chatSettingsButton", "photobaseSettingsButton", "feedSettingsButton", "vaultSettingsButton",
                "filesyncSettingsButton", "locationSettingsButton", "emailSettingsButton",
                "callsSettingsButton", "contactBookSettingsButton", "webDropButton", "homepageSettingsButton",
            ),
            AppsSettingsRowTags,
        )
        // positionInRoot: the list now runs past the test window, where boundsInRoot clips to 0.
        val tops = AppsSettingsRowTags.map { onNodeWithTag(it).assertExists().fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun homepageHasNoRowWhileItsDeveloperSwitchIsOff() = runComposeUiTest {
        apps(homepageEnabled = false)
        onNodeWithTag("homepageSettingsButton").assertDoesNotExist()
        onNodeWithTag("webDropButton").assertExists()
    }

    @Test
    fun rowsStopAtTheContentCapOnAWideWindow() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.requiredWidth(1000.dp)) { AppsSettingsScreen(actions, homepageEnabled = true) }
            }
        }
        val bounds = onNodeWithTag("contactBookSettingsButton").getUnclippedBoundsInRoot()
        val width = bounds.right - bounds.left
        assertTrue(width <= 640.dp, "row is $width wide")
    }

    @Test
    fun anAppsPageStopsAtTheContentCapToo() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.requiredWidth(1000.dp)) { FeedSettingsUi(uiState = FeedSettingsUiState(), onAction = {}, onBackClick = {}, onOpenFeed = {}) }
            }
        }
        listOf("feedOpenButton", "feedIconToggle").forEach { tag ->
            val bounds = onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue(bounds.right - bounds.left <= 640.dp, "$tag is ${bounds.right - bounds.left} wide")
        }
    }

    @Test
    fun aRowInAGroupTakesTheCardsColourAndOneOutsideKeepsTheSurface() = runComposeUiTest {
        var inside = Color.Unspecified
        var outside = Color.Unspecified
        var card = Color.Unspecified
        var surface = Color.Unspecified
        setContent {
            MaterialTheme {
                card = MaterialTheme.colorScheme.surfaceContainer
                surface = MaterialTheme.colorScheme.surface
                outside = settingsRowColor()
                SettingsGroup { inside = settingsRowColor() }
            }
        }
        waitForIdle()
        assertEquals(card, inside)
        assertEquals(surface, outside)
    }

    @Test
    fun hasNoFeatureToggles() = runComposeUiTest {
        apps()
        listOf("feedIconToggle", "filesyncIconToggle", "callsBetaToggle").forEach {
            onNodeWithTag(it).assertDoesNotExist()
        }
    }

    @Test
    fun eachAppsPageTogglesItsOwnPreference() = runComposeUiTest {
        val seen = mutableListOf<Any>()
        var page by mutableStateOf(0)
        setContent {
            MaterialTheme {
                when (page) {
                    0 -> FeedSettingsUi(FeedSettingsUiState(), { seen += it }, {})
                    else -> FilesyncSettingsUi(FilesyncSettingsUiState(iconVisible = true), { seen += it }, {})
                }
            }
        }
        tap("feedIconToggle")
        page = 1
        tap("filesyncIconToggle")
        assertEquals(
            listOf(
                FeedSettingsUiAction.SetIconVisible(false),
                FilesyncSettingsUiAction.SetIconVisible(false),
            ),
            seen,
        )
    }

    @Test
    fun theElevenNavigationRowsOpenTheirPages() = runComposeUiTest {
        apps()
        listOf(
            "chatSettingsButton" to "Chat",
            "feedSettingsButton" to "Feed",
            "vaultSettingsButton" to "Vault",
            "filesyncSettingsButton" to "Filesync",
            "photobaseSettingsButton" to "Photobase",
            "emailSettingsButton" to "Email",
            "webDropButton" to "WebDrop",
            "homepageSettingsButton" to "Homepage",
            "locationSettingsButton" to "Location",
            "contactBookSettingsButton" to "Contacts",
            "callsSettingsButton" to "Calls",
        ).forEach { (tag, route) ->
            tap(tag)
            assertEquals(route, fired.last(), tag)
        }
        assertEquals(11, fired.size)
    }

    @Test
    fun backArrowGoesBack() = runComposeUiTest {
        apps()
        onNodeWithTag("appsSettingsBackButton").performClick()
        assertEquals(listOf("back"), fired)
    }

    @Test
    fun eachPageStartsWithItsOpenRow() = runComposeUiTest {
        var page by mutableStateOf(0)
        setContent {
            MaterialTheme {
                when (page) {
                    0 -> ChatSettingsUi(ChatSettingsUiState(), {}, onBack = {}, onOpenChat = { fired += "open chat" })
                    1 -> FeedSettingsUi(FeedSettingsUiState(), {}, {}, onOpenFeed = { fired += "open feed" })
                    2 -> FilesyncSettingsUi(FilesyncSettingsUiState(), {}, {}, onOpenDrive = { fired += "open drive" })
                    3 -> WebDropSettingsUi(onBack = {}, onOpenWebDrop = { fired += "open webdrop" })
                    4 -> HomepageSettingsUi(onBack = {}, onOpenHomepage = { fired += "open homepage" })
                    else -> CallsSettingsUi(onBack = {}, onOpenCalls = { fired += "open calls" })
                }
            }
        }
        listOf("chatOpenButton", "feedOpenButton", "filesyncOpenButton", "webDropOpenButton", "homepageOpenButton", "callsOpenButton").forEachIndexed { i, tag ->
            page = i
            waitForIdle()
            tap(tag)
        }
        assertEquals(listOf("open chat", "open feed", "open drive", "open webdrop", "open homepage", "open calls"), fired)
    }

    @Test
    fun chatCantLeaveTheNavigationBar() = runComposeUiTest {
        setContent { MaterialTheme { ChatSettingsUi(ChatSettingsUiState(), {}, onBack = {}, onOpenChat = {}) } }
        onNodeWithTag("chatIconToggle").assertIsOn().assertIsNotEnabled()
    }
}
