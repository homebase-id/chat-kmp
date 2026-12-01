package id.homebase.core.widget

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class TouchPullToRefreshBoxTest {

    private fun ComposeUiTest.setList(firstItem: Int, onRefresh: () -> Unit): () -> PullToRefreshState {
        lateinit var state: PullToRefreshState
        setContent {
            state = rememberPullToRefreshState()
            TouchPullToRefreshBox(
                isRefreshing = false,
                onRefresh = onRefresh,
                state = state,
                modifier = Modifier.size(300.dp, 400.dp),
            ) {
                LazyColumn(
                    Modifier.testTag("list").fillMaxWidth().height(400.dp),
                    state = rememberLazyListState(initialFirstVisibleItemIndex = firstItem),
                ) {
                    items(50) { Text("Row $it", Modifier.height(40.dp)) }
                }
            }
        }
        return { state }
    }

    // The wheel only scrolls a list that can still move, so the pull comes from the leftover of a hard scroll
    // that reaches the top, not from wheeling at the top.
    @Test
    fun aHardWheelScrollIntoTheTopLeavesTheIndicatorHidden() = runComposeUiTest {
        var refreshes = 0
        val state = setList(firstItem = 1) { refreshes++ }

        onNodeWithTag("list").performMouseInput { scroll(-20f) }
        mainClock.advanceTimeBy(5_000)
        waitForIdle()

        assertEquals(0f, state().distanceFraction)
        assertEquals(0, refreshes)
    }

    @Test
    fun aTouchPullStillRefreshes() = runComposeUiTest {
        var refreshes = 0
        setList(firstItem = 0) { refreshes++ }

        onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 500) }
        waitForIdle()

        assertEquals(1, refreshes)
    }
}
