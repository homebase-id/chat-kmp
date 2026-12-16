package id.homebase.chat.miniapp

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.resources.MR
import id.homebase.resources.mini_app_try_again
import kotlin.test.Test
import kotlin.test.assertEquals

// A pushed route's check that fails has no other way back on desktop and the web.
@OptIn(ExperimentalTestApi::class)
class MiniAppCheckingScreenTest {
    @Test
    fun aPushedRoutesCheckingScreenHasABackArrow() = runComposeUiTest {
        var backs = 0
        setContent { MiniAppCheckingScreen(failed = true, message = MR.string.mini_app_try_again, onRetry = {}, onBack = { backs++ }) }

        onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
    }

    @Test
    fun aTabsCheckingScreenHasNone() = runComposeUiTest {
        setContent { MiniAppCheckingScreen(failed = true, message = MR.string.mini_app_try_again, onRetry = {}, onBack = null) }

        onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }
}
