package id.homebase.core.media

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
import kotlin.test.fail

@OptIn(ExperimentalTestApi::class)
class QueuedPageFlingTest {

    private lateinit var scope: CoroutineScope

    private fun ComposeUiTest.showPager(pages: Int = 10, fling: @Composable (PagerState) -> TargetedFlingBehavior): PagerState {
        lateinit var pager: PagerState
        mainClock.autoAdvance = false
        setContent {
            scope = rememberCoroutineScope()
            val state = rememberPagerState { pages }.also { pager = it }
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

    private fun ComposeUiTest.settle(pager: PagerState): Int {
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(0f, pager.currentPageOffsetFraction)
        return pager.settledPage
    }

    private fun ComposeUiTest.flickDuringTheSettle(pager: PagerState) {
        flickForward()
        flingTo(pager, 0.55f)
        assertEquals(0, pager.layoutInfo.visiblePagesInfo.first().index)
        flickForward()
    }

    private fun ComposeUiTest.flingTo(pager: PagerState, at: Float) {
        repeat(120) {
            if (pager.currentPage + pager.currentPageOffsetFraction >= at) return
            mainClock.advanceTimeByFrame()
        }
        fail("the fling stopped short of $at")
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

    @Test
    fun aFlingStoppedByAScrollToAPageLeavesNothingQueued() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        flickForward()
        flingTo(pager, 0.55f)
        scope.launch { pager.scrollToPage(0) }
        assertEquals(0, settle(pager))
        mainClock.autoAdvance = false
        flickForward()
        assertEquals(1, settle(pager))
    }

    @Test
    fun catchingAFlingAndLettingGoSlowlySnapsToTheNearestPage() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        flickForward()
        flingTo(pager, 0.55f)
        onNodeWithTag("pager").performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(-4f, 0f), delayMillis = 40) }
            up()
        }
        assertEquals(1, settle(pager))
    }

    @Test
    fun aFlickAfterDraggingBackPastWhereTheFlingStartedTurnsOnePage() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        flickForward()
        flingTo(pager, 0.55f)
        onNodeWithTag("pager").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(40.dp.toPx(), 0f), delayMillis = 50) }
            repeat(4) { moveBy(Offset(-40.dp.toPx(), 0f), delayMillis = 16) }
            up()
        }
        assertEquals(1, settle(pager))
    }

    @Test
    fun aFlickOnAnEmptyPagerDoesNothing() = runComposeUiTest {
        val pager = showPager(pages = 0) { rememberQueuedPageFling(it) }
        flickForward()
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(0, pager.currentPage)
    }

    @Test
    fun eightQuickFlicksTurnEightPages() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        repeat(8) {
            flickForward()
            mainClock.advanceTimeBy(16)
        }
        assertEquals(8, settle(pager))
    }

    @Test
    fun theTargetPageDuringAQueuedFlingIsWhereItIsGoing() = runComposeUiTest {
        val pager = showPager { rememberQueuedPageFling(it) }
        repeat(3) {
            flickForward()
            mainClock.advanceTimeBy(48)
        }
        mainClock.advanceTimeByFrame()
        assertEquals(3, pager.targetPage)
        settle(pager)
    }

    @Test
    fun aMediaPagerQueuesFlicksByDefault() = runComposeUiTest {
        lateinit var pager: PagerState
        mainClock.autoAdvance = false
        setContent {
            val state = rememberPagerState { 10 }.also { pager = it }
            Box(Modifier.size(400.dp, 800.dp)) { MediaPager(10, Modifier.testTag("pager"), state) { Box(Modifier.fillMaxSize()) } }
        }
        mainClock.advanceTimeByFrame()
        flickDuringTheSettle(pager)
        assertEquals(2, settle(pager))
    }
}
