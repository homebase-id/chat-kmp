package id.homebase.chat.widget

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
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
}
