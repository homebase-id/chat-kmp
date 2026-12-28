@file:OptIn(ExperimentalTestApi::class)

package id.homebase.chat.widget

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ScrollTowardsNewestByHandTest {

    private val list = LazyListState(firstVisibleItemIndex = 50)
    private lateinit var scope: CoroutineScope
    private var heard = 0

    private fun ComposeUiTest.show() {
        setContent {
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.testTag("list").size(300.dp, 600.dp).onScrollTowardsNewestByHand { heard++ }, state = list) {
                items(100) { Box(Modifier.fillMaxWidth().height(50.dp)) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.isHeard(scroll: ComposeUiTest.() -> Unit): Boolean {
        heard = 0
        val before = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        scroll()
        waitForIdle()
        assertNotEquals(before, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset, "it didn't scroll at all")
        return heard > 0
    }

    private fun ComposeUiTest.touch(gesture: TouchInjectionScope.() -> Unit) {
        onNodeWithTag("list").performTouchInput(gesture)
    }

    @Test
    fun aFingerAndTheWheelTowardsTheNewestAre() = runComposeUiTest {
        show()
        assertEquals(true, isHeard { touch { swipeUp() } })
        assertEquals(true, isHeard { onNodeWithTag("list").performMouseInput { scroll(3f) } })
    }

    @Test
    fun towardsOlderMessagesArent() = runComposeUiTest {
        show()
        assertEquals(false, isHeard { touch { swipeDown() } })
        assertEquals(false, isHeard { onNodeWithTag("list").performMouseInput { scroll(-3f) } })
    }

    @Test
    fun aListThatMovesByItselfIsnt() = runComposeUiTest {
        show()
        assertEquals(false, isHeard { scope.launch { list.animateScrollBy(400f) } })
        assertEquals(false, isHeard { scope.launch { list.animateScrollToItem(70) } })
        assertEquals(false, isHeard { list.requestScrollToItem(80) })
    }
}
