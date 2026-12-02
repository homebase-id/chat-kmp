package id.homebase.photobase.ui

import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class QueuedPageFlingTest {

    private class Pager(val state: PagerState, val scope: CoroutineScope)

    private fun ComposeUiTest.showPager(fling: @Composable (PagerState) -> TargetedFlingBehavior): Pager {
        lateinit var pager: Pager
        mainClock.autoAdvance = false
        setContent {
            val state = rememberPagerState { 10 }
            pager = Pager(state, rememberCoroutineScope())
            Box(Modifier.size(400.dp, 800.dp)) {
                HorizontalPager(state, Modifier.fillMaxSize().testTag("pager"), flingBehavior = fling(state), pageSpacing = 24.dp) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        mainClock.advanceTimeByFrame()
        return pager
    }

    private fun ComposeUiTest.flickForward() = onNodeWithTag("pager").performTouchInput {
        down(Offset(width * 0.8f, height * 0.5f))
        repeat(4) { moveBy(Offset(-40.dp.toPx(), 0f), delayMillis = 16) }
        up()
    }

    private fun ComposeUiTest.settle(pager: Pager): Int {
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(0f, pager.state.currentPageOffsetFraction)
        return pager.state.settledPage
    }

    /** Flicks forward again while the first flick's fling is still short of page 1, the first visible page still 0. */
    private fun ComposeUiTest.flickDuringTheSettle(pager: Pager) {
        flickForward()
        while (pager.state.currentPage + pager.state.currentPageOffsetFraction < 0.55f) mainClock.advanceTimeByFrame()
        assertEquals(0, pager.state.layoutInfo.visiblePagesInfo.first().index)
        flickForward()
    }

    @Test
    fun composesOwnFlingLosesAFlickDuringTheSettle() = runComposeUiTest {
        val pager = showPager { PagerDefaults.flingBehavior(it) }
        flickDuringTheSettle(pager)
        assertEquals(1, settle(pager))
    }

    @Test
    fun aFlickDuringTheSettleTurnsOneMorePage() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        flickDuringTheSettle(pager)
        assertEquals(2, settle(pager))
    }

    @Test
    fun eachFlickThatCutsOffTheLastTurnsOneMorePage() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        repeat(3) {
            flickForward()
            mainClock.advanceTimeBy(48)
        }
        assertEquals(3, settle(pager))
    }

    @Test
    fun aFlingThatArrivesClearsTheQueue() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        flickForward()
        assertEquals(1, settle(pager))
        mainClock.autoAdvance = false
        flickForward()
        assertEquals(2, settle(pager))
    }
}
