package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.unit.dp
import id.homebase.chat.calling.CallActionButtons
import id.homebase.chat.calling.CallStarter
import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test
    fun hoveringTheBubbleAttachButtonShowsItsLabelAndStillClicks() = runComposeUiTest {
        var clicks = 0
        setContent {
            MaterialTheme {
                Box(Modifier.padding(80.dp)) { Bubble(showSendButton = false, onAddAttachmentClick = { clicks++ }) }
            }
        }
        onNodeWithTag("attachment_fab").hover()
        waitUntilAtLeastOneExists(hasText("Attachment options"), timeoutMillis = 3_000)
        onNodeWithTag("attachment_fab").performClick()
        waitForIdle()
        assertEquals(1, clicks)
    }

    @Test
    fun hoveringTheBubbleSendButtonStillShowsTheSendShortcut() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.padding(80.dp)) { Bubble(showSendButton = true) }
            }
        }
        onNodeWithTag("send_fab").hover()
        waitUntilAtLeastOneExists(hasText("Send (Shift+Enter)"), timeoutMillis = 3_000)
        onNode(hasText("Attachment options")).assertDoesNotExist()
    }

    @Composable
    private fun Bubble(showSendButton: Boolean, onAddAttachmentClick: () -> Unit = {}) = UnifiedInputBubble(
        replyToMessage = null,
        onDismissReply = {},
        editExistingMode = false,
        showSendButton = showSendButton,
        isRecordingActive = false,
        onSendMessage = {},
        onCancelEdit = {},
        onAddAttachmentClick = onAddAttachmentClick,
    ) {}
}
