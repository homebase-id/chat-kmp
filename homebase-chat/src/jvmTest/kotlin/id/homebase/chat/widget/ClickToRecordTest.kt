package id.homebase.chat.widget

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ClickToRecordTest {

    private class Calls {
        var started = 0
        var sent = 0
        var cancelled = 0
    }

    private fun ComposeUiTest.composer(): Calls {
        val calls = Calls()
        setContent {
            WithComposerPreferences {
                HomebaseTheme {
                    MessageTextFieldCompact(
                        focusRequester = remember { FocusRequester() },
                        state = rememberRichTextState(),
                        mentionTargets = emptyList(),
                        payloadRenderers = emptyList(),
                        recordingData = null,
                        onCancelAttachment = {},
                        editExistingMode = false,
                        showingEmojiSheet = false,
                        onEmojiClick = {},
                        onKeyboardClick = {},
                        onAddAttachmentClick = {},
                        onCameraClick = {},
                        onRecordingStarted = { calls.started++ },
                        onRecordingStopped = { calls.sent++ },
                        onRecordingCancelled = { calls.cancelled++ },
                        onRecordingHelp = {},
                        onSendMessage = {},
                        onCancelEdit = {},
                    )
                }
            }
        }
        return calls
    }

    @Test
    fun oneClickStartsAndSendSends() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_bar").assertExists()
        assertEquals(1, calls.started)

        onNodeWithTag("recording_send").performClick()
        onNodeWithTag("recording_bar").assertDoesNotExist()
        assertEquals(1 to 0, calls.sent to calls.cancelled)
    }

    @Test
    fun cancelButtonDiscards() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_cancel").performClick()
        onNodeWithTag("recording_bar").assertDoesNotExist()
        assertEquals(0 to 1, calls.sent to calls.cancelled)
    }

    @Test
    fun escapeCancelsAndEnterSends() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_bar").performKeyInput { pressKey(Key.Escape) }
        assertEquals(0 to 1, calls.sent to calls.cancelled)

        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_bar").performKeyInput { pressKey(Key.Enter) }
        assertEquals(1 to 1, calls.sent to calls.cancelled)
        assertEquals(2, calls.started)
    }
}
