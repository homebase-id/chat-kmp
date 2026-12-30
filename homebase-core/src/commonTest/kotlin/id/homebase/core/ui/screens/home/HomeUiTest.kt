package id.homebase.core.ui.screens.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.screens.settings.AppsPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HomeUiTest {

    @Test
    fun theEmailCardOpensEmailAndNoOtherCardIsLost() = runComposeUiTest {
        setTestLocale("en-US")
        var clicked = false
        setContent {
            MaterialTheme {
                HomeUi(
                    uiState = HomeUiState(appVersion = "1"),
                    onAction = {},
                    onOpenApp = { if (it == AppsPage.Email) clicked = true },
                    callsAvailable = true,
                )
            }
        }
        onNode(hasTestTag("homeEmailCard") and hasText("Email", substring = true), useUnmergedTree = false)
            .performScrollTo()
            .assertExists()
        onNodeWithTag("homeEmailCard").performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(clicked)
        listOf("Vault", "WebDrop", "Drive", "Photos", "Feed", "Location", "Contacts", "Calls").forEach {
            onNodeWithText(it).assertExists()
        }
    }

    @Test
    fun theCardsRunInTheOrderOfSettingsAppsAndTheNavigationBar() = runComposeUiTest {
        setTestLocale("en-US")
        setContent { MaterialTheme { HomeUi(uiState = HomeUiState(appVersion = "1"), onAction = {}, callsAvailable = true, homepageEnabled = true) } }
        val titles = listOf("Photos", "Feed", "Vault", "Drive", "Location", "Email", "Calls", "Contacts", "WebDrop", "Homepage")
        val tops = titles.map { onNodeWithText(it, useUnmergedTree = true).assertExists().fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops, "cards in AppsPage's order")
    }

    @Test
    fun theFeedCardOpensFeedForWhenItIsOffTheNavigationBar() = runComposeUiTest {
        setTestLocale("en-US")
        var clicked = false
        setContent { MaterialTheme { HomeUi(uiState = HomeUiState(appVersion = "1"), onAction = {}, onOpenApp = { if (it == AppsPage.Feed) clicked = true }) } }
        onNodeWithTag("homeFeedCard").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(clicked)
    }

    @Test
    fun homepageHasNoCardWhileItsDeveloperSwitchIsOff() = runComposeUiTest {
        setTestLocale("en-US")
        setContent { MaterialTheme { HomeUi(uiState = HomeUiState(appVersion = "1"), onAction = {}) } }
        onNodeWithText("WebDrop").assertExists()
        onNodeWithText("Homepage").assertDoesNotExist()
    }
}
