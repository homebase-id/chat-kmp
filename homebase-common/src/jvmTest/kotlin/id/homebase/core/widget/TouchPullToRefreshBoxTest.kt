package id.homebase.core.widget

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class TouchPullToRefreshBoxTest {

    private var refreshes = 0
    private lateinit var pull: PullToRefreshState
    private lateinit var list: LazyListState
    private var flingLeftoverAtTheTop = 0f
    private var userLeftoverAtTheTop = 0f
    private val parent = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (available.y > 0f) {
                if (source == NestedScrollSource.SideEffect) flingLeftoverAtTheTop += available.y
                else userLeftoverAtTheTop += available.y
            }
            return Offset.Zero
        }
    }

    private fun ComposeUiTest.setList(firstItem: Int, isRefreshing: Boolean = false) {
        setContent {
            pull = rememberPullToRefreshState()
            list = rememberLazyListState(initialFirstVisibleItemIndex = firstItem)
            TouchPullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { refreshes++ },
                state = pull,
                modifier = Modifier.size(300.dp, 400.dp).nestedScroll(parent),
            ) {
                LazyColumn(Modifier.testTag("list").fillMaxWidth().height(400.dp), state = list) {
                    items(50) { Text("Row $it", Modifier.testTag("row$it").height(40.dp).focusable()) }
                }
            }
        }
    }

    private fun ComposeUiTest.assertSettledAtTheTopWithoutAPull() {
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
        assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals(0f, pull.distanceFraction)
        assertEquals(0, refreshes)
    }

    // A wheel at the top does nothing; the pull comes from the leftover of a scroll that reaches the top.
    @Test
    fun aHardWheelScrollIntoTheTopLeavesTheIndicatorHidden() = runComposeUiTest {
        setList(firstItem = 1)
        onNodeWithTag("list").performMouseInput { scroll(-20f) }
        assertSettledAtTheTopWithoutAPull()
    }

    @Test
    fun whileRefreshingAWheelLeftoverReachesTheParents() = runComposeUiTest {
        setList(firstItem = 1, isRefreshing = true)
        onNodeWithTag("list").performMouseInput { scroll(-20f) }
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
        assertTrue(userLeftoverAtTheTop > 0f)
    }

    @Test
    fun pageUpIntoTheTopLeavesTheIndicatorHidden() = runComposeUiTest {
        setList(firstItem = 1)
        onNodeWithTag("row1").requestFocus()
        onNodeWithTag("row1").performKeyInput { pressKey(Key.PageUp) }
        assertSettledAtTheTopWithoutAPull()
    }

    @Test
    fun pageUpAfterATouchTapLeavesTheIndicatorHidden() = runComposeUiTest {
        setList(firstItem = 1)
        onNodeWithTag("row1").performTouchInput { click() }
        onNodeWithTag("row1").requestFocus()
        onNodeWithTag("row1").performKeyInput { pressKey(Key.PageUp) }
        assertSettledAtTheTopWithoutAPull()
    }

    @Test
    fun aTouchPullStillRefreshes() = runComposeUiTest {
        setList(firstItem = 0)
        onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 500) }
        waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun aTouchFlingIntoTheTopPassesItsLeftoverOn() = runComposeUiTest {
        setList(firstItem = 3)
        onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 10f, endY = top + 90f, durationMillis = 50) }
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
        assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals(0, refreshes)
        assertTrue(flingLeftoverAtTheTop > 0f)
    }

    @Test
    fun aTouchPullAfterAWheelScrollStillRefreshes() = runComposeUiTest {
        setList(firstItem = 1)
        onNodeWithTag("list").performMouseInput { scroll(-20f) }
        mainClock.advanceTimeBy(5_000)
        onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 500) }
        waitForIdle()
        assertEquals(1, refreshes)
    }
}
