package id.homebase.core.ui.screens.feed

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PostComposeCaptionTest {

    private fun ComposeUiTest.show(caption: String, onCaptionChange: (String) -> Unit) = setContent {
        HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
            Surface {
                PostComposeContent(
                    state = PostComposeUiState(caption = caption),
                    snackbarHostState = remember { SnackbarHostState() },
                    onClose = {},
                    onPost = {},
                    onCaptionChange = onCaptionChange,
                    onAddMedia = {},
                    onAddPdf = {},
                    onCamera = {},
                    onRemoveAttachment = {},
                )
            }
        }
    }

    @Test
    fun `a typed caption reaches the view model`() = runDesktopComposeUiTest(411, 820) {
        var reported = ""
        show("") { reported = it }
        onNode(hasSetTextAction()).performTextInput("Second breakfast")
        waitForIdle()
        assertEquals("Second breakfast", reported)
    }

    @Test
    fun `a kept caption shows instead of the placeholder`() = runDesktopComposeUiTest(411, 820) {
        show("Second breakfast") {}
        onNodeWithText("Second breakfast").assertExists()
        onNodeWithText("What's up?").assertDoesNotExist()
    }
}
