package id.homebase.core.media

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.github.panpf.zoomimage.compose.rememberZoomState
import com.github.panpf.zoomimage.compose.zoom.zoom
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals

/** Photos pages its photos with a pager whose every page is a nested one-photo [MediaPager] holding a zoomable. */
@OptIn(ExperimentalTestApi::class)
class MediaPagerSwipeTest {

    @Composable
    private fun ZoomablePhoto(zoomedTo: Float?) {
        val zoomState = rememberZoomState()
        if (zoomedTo != null) {
            LaunchedEffect(Unit) {
                snapshotFlow { zoomState.zoomable.containerSize }.first { it != IntSize.Zero }
                zoomState.zoomable.scale(zoomedTo)
            }
        }
        Box(Modifier.fillMaxSize().zoom(zoomState.zoomable))
    }

    private fun settledPageAfterSwipe(
        fraction: Float,
        millis: Long,
        zoomedTo: Float? = null,
        pager: @Composable (PagerState, Modifier, @Composable () -> Unit) -> Unit = { state, modifier, photo ->
            HorizontalPager(state, modifier, pageSpacing = 24.dp) { MediaPager(pageCount = 1, nested = true) { photo() } }
        },
    ): Int {
        lateinit var state: PagerState
        runComposeUiTest {
            setContent {
                state = rememberPagerState { 3 }
                pager(state, Modifier.fillMaxSize().testTag("viewer")) { ZoomablePhoto(zoomedTo) }
            }
            onNodeWithTag("viewer").performTouchInput {
                val start = width * 0.8f
                swipeLeft(startX = start, endX = start - width * fraction, durationMillis = millis)
            }
            waitForIdle()
        }
        return state.settledPage
    }

    @Test
    fun aShortFlickOnAOnePhotoViewerTurnsToTheNextPhoto() {
        assertEquals(1, settledPageAfterSwipe(0.15f, 80))
        assertEquals(1, settledPageAfterSwipe(0.25f, 100))
    }

    @Test
    fun aSmallSlowDragSpringsBack() {
        assertEquals(0, settledPageAfterSwipe(0.10f, 1000))
    }

    @Test
    fun dragsOnAZoomedPhotoPanItAndKeepThePhoto() {
        assertEquals(0, settledPageAfterSwipe(0.25f, 100, zoomedTo = 3f))
        assertEquals(0, settledPageAfterSwipe(0.30f, 1000, zoomedTo = 3f))
    }

    @Test
    fun aShortFlickStillTurnsThePhotosOfOneMessage() {
        assertEquals(1, settledPageAfterSwipe(0.15f, 80) { state, modifier, photo ->
            MediaPager(pageCount = 3, modifier = modifier, state = state) { photo() }
        })
    }

    // The Moments viewer: newest at the bottom, so a swipe down brings in the next page from above.
    @Test
    fun aSwipeDownTurnsAReversedVerticalPager() {
        lateinit var state: PagerState
        runComposeUiTest {
            setContent {
                state = rememberPagerState { 3 }
                MediaPager(
                    pageCount = 3,
                    modifier = Modifier.testTag("viewer"),
                    orientation = Orientation.Vertical,
                    reverseLayout = true,
                    state = state,
                    pageSpacing = 0.dp,
                ) { Box(Modifier.fillMaxSize()) }
            }
            onNodeWithTag("viewer").performTouchInput {
                swipeDown(startY = height * 0.2f, endY = height * 0.5f, durationMillis = 100)
            }
            waitForIdle()
        }
        assertEquals(1, state.settledPage)
    }

    @Test
    fun aSwipeThatStartsOnBarsOverThePagerStillTurnsIt() {
        lateinit var state: PagerState
        runComposeUiTest {
            setContent {
                state = rememberPagerState { 3 }
                Box(Modifier.fillMaxSize().testTag("viewer")) {
                    MediaPager(pageCount = 3, orientation = Orientation.Vertical, state = state) { Box(Modifier.fillMaxSize()) }
                    Box(Modifier.fillMaxSize().sharesGesturesWithPagerBelow()) {
                        // A bar's surface catches every touch on it.
                        Box(Modifier.fillMaxSize().pointerInput(Unit) {})
                    }
                }
            }
            onNodeWithTag("viewer").performTouchInput {
                swipeUp(startY = height * 0.8f, endY = height * 0.5f, durationMillis = 100)
            }
            waitForIdle()
        }
        assertEquals(1, state.settledPage)
    }

    @Test
    fun aTapOnABarsButtonOverThePagerStillClicksIt() {
        var clicks = 0
        runComposeUiTest {
            setContent {
                Box(Modifier.fillMaxSize()) {
                    MediaPager(pageCount = 3, orientation = Orientation.Vertical) { Box(Modifier.fillMaxSize()) }
                    Box(Modifier.fillMaxSize().sharesGesturesWithPagerBelow()) {
                        Box(Modifier.size(48.dp).testTag("button").clickable { clicks++ })
                    }
                }
            }
            onNodeWithTag("button").performClick()
            waitForIdle()
        }
        assertEquals(1, clicks)
    }
}
