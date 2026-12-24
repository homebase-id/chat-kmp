package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// A newest row taller than the viewport, as a profile card or a long message is on a phone.
@OptIn(ExperimentalTestApi::class)
class ListEndTest {

    private var width by mutableStateOf(300.dp)
    private lateinit var scope: CoroutineScope

    private fun ComposeUiTest.chat(state: LazyListState, withEnd: Boolean) {
        setContent {
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.size(width, 400.dp), state = state) {
                items(50) { i ->
                    WrappingRow(if (i == 49) 180_000f else 15_000f)
                }
                if (withEnd) listEnd()
            }
            KeepListEndInView(state, Unit)
        }
        waitForIdle()
    }

    @Test
    fun scrollToBottomStopsShortOfATallLastRowWithoutTheListEnd() = runComposeUiTest {
        val state = LazyListState()
        chat(state, withEnd = false)
        scope.launch { state.animateScrollToNewestItem() }
        waitForIdle()
        assertTrue(state.canScrollForward)
    }

    @Test
    fun scrollToBottomShowsAllOfATallLastRow() = runComposeUiTest {
        val state = LazyListState()
        chat(state, withEnd = true)
        scope.launch { state.animateScrollToNewestItem() }
        waitForIdle()
        assertFalse(state.canScrollForward)
    }

    @Test
    fun openingAtTheBottomShowsAllOfATallLastRow() = runComposeUiTest {
        val state = LazyListState(firstVisibleItemIndex = Int.MAX_VALUE)
        chat(state, withEnd = true)
        assertFalse(state.canScrollForward)
    }

    @Test
    fun aHalfVisibleTallLastRowDoesNotCountAsTheBottom() = runComposeUiTest {
        val state = LazyListState(firstVisibleItemIndex = 49)
        chat(state, withEnd = true)
        assertTrue(state.canScrollForward)
        val info = state.layoutInfo
        assertNotEquals(info.totalItemsCount - 1, info.visibleItemsInfo.last().index)
    }

    @Test
    fun narrowingTheWindowAtTheBottomKeepsTheEndInView() = runComposeUiTest {
        val state = LazyListState()
        chat(state, withEnd = true)
        scope.launch { state.animateScrollToNewestItem() }
        waitForIdle()
        width = 200.dp
        waitForIdle()
        assertFalse(state.canScrollForward)
    }

    @Composable
    private fun WrappingRow(area: Float) {
        // Narrower is taller, as wrapped text is.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(Dp(area / maxWidth.value)))
        }
    }
}
