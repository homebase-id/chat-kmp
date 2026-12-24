package id.homebase.chat.widget

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, InternalTestApi::class, InternalComposeUiApi::class)
class PopupWithScrimBackTest {

    private var mode by mutableStateOf(MessagePopupMode.All)
    private val back = BackProbe()

    @Test
    fun `back closes the long-press menu and stays in the conversation`() = runSkikoComposeUiTest {
        setContent {
            back.Install()
            MaterialTheme {
                val transition = updateTransition(mode, label = "test")
                if (transition.shownMode != MessagePopupMode.None) {
                    PopupWithScrim(transition, onDismissRequest = { mode = MessagePopupMode.None }) {
                        Box(Modifier.size(40.dp))
                    }
                }
            }
        }
        waitForIdle()

        runOnIdle { back.press() }
        waitForIdle()

        assertEquals<MessagePopupMode>(MessagePopupMode.None, mode)
        assertEquals(0, back.screenBacks)
    }

    // Android and iOS keep screen readers inside a popup only when it takes focus; otherwise the chat stays reachable.
    @Test
    fun `the long-press menu takes keys from the chat behind it`() = runSkikoComposeUiTest {
        mode = MessagePopupMode.None
        var chatKeys = 0
        setContent {
            MaterialTheme {
                val chat = remember { FocusRequester() }
                Box(Modifier.size(40.dp).focusRequester(chat).onKeyEvent { chatKeys++; true }.focusable())
                LaunchedEffect(Unit) { chat.requestFocus() }
                val transition = updateTransition(mode, label = "test")
                if (transition.shownMode != MessagePopupMode.None) {
                    PopupWithScrim(transition, onDismissRequest = { mode = MessagePopupMode.None }) {
                        Box(Modifier.size(40.dp))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { scene.sendKeyEvent(KeyEvent(Key.A, KeyEventType.KeyDown)) }
        assertEquals(1, chatKeys)

        mode = MessagePopupMode.All
        waitForIdle()
        runOnIdle { scene.sendKeyEvent(KeyEvent(Key.A, KeyEventType.KeyDown)) }

        assertEquals(1, chatKeys)
    }
}
