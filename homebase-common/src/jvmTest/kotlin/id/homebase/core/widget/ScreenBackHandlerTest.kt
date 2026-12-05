package id.homebase.core.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class ScreenBackHandlerTest {

    private var enabled by mutableStateOf(true)
    private var backs = 0

    private val back = SystemBack()

    private fun run(block: () -> Unit) = runSkikoComposeUiTest {
        setContent {
            back.Attach()
            ScreenBackHandler(enabled = enabled) { backs++ }
        }
        waitForIdle()
        block()
        waitForIdle()
    }

    @Test
    fun `system back runs the handler once while enabled`() {
        enabled = true
        backs = 0
        run { back.press() }
        assertEquals(1, backs)
    }

    @Test
    fun `system back is not consumed while disabled`() {
        enabled = false
        backs = 0
        run { back.press() }
        assertEquals(0, backs)
    }
}
