package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ViewerActionBarTest {

    @Test
    fun `the bar is no taller than Google Photos' bar`() = runComposeUiTest {
        setContent {
            HomebaseTheme(darkTheme = true) {
                Box(Modifier.width(393.dp).testTag("bar")) {
                    ViewerActionBar(listOf("Share", "Add to", "Bin").map { ViewerAction(it, Icons.Outlined.Share) {} })
                }
            }
        }
        // Measured on a Pixel 5: Google's actions are 52 dp tall and end 6.5 dp above the navigation inset.
        onNodeWithText("Add to").assertHeightIsEqualTo(52.dp)
        onNodeWithTag("bar").assertHeightIsEqualTo(58.dp)
    }
}
