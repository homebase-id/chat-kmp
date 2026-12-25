package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.unit.dp
import id.homebase.chat.calling.CallActionButtons
import id.homebase.chat.calling.CallStarter
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class IconButtonTooltipTest {

    private fun SemanticsNodeInteraction.hover() = performMouseInput { moveTo(center) }

    @Test
    fun hoveringAFormattingButtonShowsItsLabel() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.padding(80.dp)) {
                    RichTextStyleButton(onClick = {}, icon = Icons.Outlined.FormatBold, contentDescription = "Bold")
                }
            }
        }
        onNodeWithContentDescription("Bold").hover()
        waitUntilAtLeastOneExists(hasText("Bold"), timeoutMillis = 3_000)
    }

    @Test
    fun hoveringACallButtonShowsItsLabel() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Row(Modifier.padding(80.dp)) {
                    CallActionButtons(CallStarter(idle = true, start = {}))
                }
            }
        }
        onNodeWithContentDescription("Voice call", substring = true, ignoreCase = true).hover()
        waitUntilAtLeastOneExists(hasText("Voice call", substring = true, ignoreCase = true), timeoutMillis = 3_000)
    }

    @Test
    fun hoveringTheEmojiButtonWhileTheSheetIsOpenNamesTheKeyboard() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.padding(80.dp)) {
                    EmojiToggleButton(
                        showingEmojiSheet = true,
                        contentDescription = "Emoji options",
                        focusRequester = FocusRequester(),
                        popoverContent = null,
                        onEmojiClick = {},
                        onKeyboardClick = {},
                    )
                }
            }
        }
        onNodeWithContentDescription("Show keyboard").hover()
        waitUntilAtLeastOneExists(hasText("Show keyboard"), timeoutMillis = 3_000)
    }
}
