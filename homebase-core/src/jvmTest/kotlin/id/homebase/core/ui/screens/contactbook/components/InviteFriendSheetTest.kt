package id.homebase.core.ui.screens.contactbook.components

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class InviteFriendSheetTest {
    @Test
    fun shortWindow_keepsItsButtonsWhole() = runDesktopComposeUiTest(852, 300) {
        setContent { HomebaseTheme(darkTheme = false) { InviteFriendSheet("frodo.baggins.demo.rocks", onDismiss = {}) } }
        waitForIdle()
        onNode(hasText("Email", substring = true) and hasClickAction()).assertHeightIsAtLeast(40.dp)
        onNodeWithText("https://homebase.id/sign-up", substring = true).assertExists()
    }
}
