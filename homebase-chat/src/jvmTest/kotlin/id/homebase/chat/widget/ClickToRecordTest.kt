package id.homebase.chat.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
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

    private fun ComposeUiTest.composer(enterSendsMessage: Boolean = true): Calls {
        val calls = Calls()
        setContent {
            WithComposerPreferences(enterSendsMessage) {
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

        pastDoubleClickGuard()
        onNodeWithTag("recording_send").performClick()
        onNodeWithTag("recording_bar").assertDoesNotExist()
        assertEquals(1 to 0, calls.sent to calls.cancelled)
    }

    @Test
    fun doubleClickOnTheMicDoesNotSendAnEmptyTake() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_send").performClick()
        onNodeWithTag("recording_bar").assertExists()
        assertEquals(0, calls.sent)
    }

    @Test
    fun doubleClickOnSendDoesNotStartAnotherRecording() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        pastDoubleClickGuard()
        onNodeWithTag("recording_send").performClick()
        onNodeWithTag("mic_button").performClick()
        onNodeWithTag("recording_bar").assertDoesNotExist()
        assertEquals(1, calls.started)
    }

    @Test
    fun cancelButtonDiscards() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        pastDoubleClickGuard()
        onNodeWithTag("recording_cancel").performClick()
        onNodeWithTag("recording_bar").assertDoesNotExist()
        assertEquals(0 to 1, calls.sent to calls.cancelled)
    }

    @Test
    fun escapeCancelsAndEnterSends() = runComposeUiTest {
        val calls = composer()
        onNodeWithTag("mic_button").performClick()
        pastDoubleClickGuard()
        onNodeWithTag("recording_bar").performKeyInput { pressKey(Key.Escape) }
        assertEquals(0 to 1, calls.sent to calls.cancelled)
        onNode(hasSetTextAction()).assertIsFocused()

        pastDoubleClickGuard()
        onNodeWithTag("mic_button").performClick()
        pastDoubleClickGuard()
        onNodeWithTag("recording_bar").performKeyInput { pressKey(Key.Enter) }
        assertEquals(1 to 1, calls.sent to calls.cancelled)
        assertEquals(2, calls.started)
    }

    @Test
    fun enterFollowsTheSendPreference() = runComposeUiTest {
        val calls = composer(enterSendsMessage = false)
        onNodeWithTag("mic_button").performClick()
        pastDoubleClickGuard()
        onNodeWithTag("recording_bar").performKeyInput { pressKey(Key.Enter) }
        assertEquals(0, calls.sent)

        onNodeWithTag("recording_bar").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        assertEquals(1, calls.sent)
    }

    @Test
    fun leavingWhileRecordingCancelsEvenIfTheClosingPaneDropsItsCallbacks() = runComposeUiTest {
        var shown by mutableStateOf(true)
        var closing by mutableStateOf(false)
        val calls = Calls()
        setContent {
            WithComposerPreferences {
                HomebaseTheme {
                    if (shown) {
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
                            onRecordingCancelled = if (closing) ({}) else ({ calls.cancelled++ }),
                            onRecordingHelp = {},
                            onSendMessage = {},
                            onCancelEdit = {},
                        )
                    }
                }
            }
        }
        onNodeWithTag("mic_button").performClick()
        runOnIdle { closing = true }
        waitForIdle()
        runOnIdle { shown = false }
        waitForIdle()
        assertEquals(1, calls.cancelled)
    }

    private fun pastDoubleClickGuard() = Thread.sleep(600)
}
