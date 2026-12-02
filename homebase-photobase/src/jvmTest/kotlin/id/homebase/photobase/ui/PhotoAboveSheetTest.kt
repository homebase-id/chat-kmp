package id.homebase.photobase.ui

import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.AdaptiveSheetEdge
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PhotoAboveSheetTest {
    private val page = Size(400f, 800f)

    @Test
    fun aClosedSheetLeavesThePageAsItIs() {
        assertEquals(PageFit(1f, 0f), fitAbove(page, foot = 800f, bars = 50f, aspect = 1f))
    }

    @Test
    fun thePhotoEasesBelowTheBarsAsTheFootRises() {
        // A page-tall photo: the room loses 10 at each end, so it shrinks in place rather than jumping 50 down.
        assertEquals(PageFit(0.975f, 0f), fitAbove(page, foot = 790f, bars = 50f, aspect = 0.5f))
    }

    @Test
    fun aPhotoTallerThanTheRoomShrinksToFitBetweenTheBarsAndTheSheet() {
        // A square photo is 400 tall on this page; 350 is left between the bars and the sheet.
        assertEquals(PageFit(0.875f, -175f), fitAbove(page, foot = 400f, bars = 50f, aspect = 1f))
    }

    @Test
    fun aWidePhotoThatFitsOnlyMovesUp() {
        assertEquals(PageFit(1f, -175f), fitAbove(page, foot = 400f, bars = 50f, aspect = 2f))
    }

    @Test
    fun aSheetThatLeavesNoRoomShrinksThePhotoToNothing() {
        assertEquals(0f, fitAbove(page, foot = 30f, bars = 50f, aspect = 1f).scale)
    }

    @Test
    fun aSwipeUpCarriesThePhotoOntoTheSheetWithoutDroppingBack() = runSkikoComposeUiTest(size = page) {
        val edge = AdaptiveSheetEdge()
        lateinit var above: PhotoAboveSheet
        showViewer(edge) { above = it }
        val full = photoBottom()

        onNodeWithTag(VIEWER).performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        waitForIdle()
        val lifted = photoBottom()
        assertTrue(lifted < full, "the photo follows the finger up")

        mainClock.autoAdvance = false
        onNodeWithTag(VIEWER).performTouchInput { up() }
        var last = lifted
        repeat(120) {
            mainClock.advanceTimeByFrame()
            val now = photoBottom()
            assertTrue(now <= last + 0.5.dp, "frame $it: the photo dropped from $last to $now")
            last = now
        }
        mainClock.autoAdvance = true
        waitForIdle()

        assertEquals(0f, above.lift.value)
        val sheetTop = with(density) { edge.top!!.toDp() }
        assertTrue(photoBottom() <= sheetTop + 0.5.dp, "the photo sits above the sheet")

        onNodeWithText(CLOSE).performClick()
        waitForIdle()
        assertEquals(full, photoBottom())
    }

    @Test
    fun theReleasedPhotoKeepsRisingWhileTheSheetOpens() = runSkikoComposeUiTest(size = page) {
        showViewer(AdaptiveSheetEdge()) {}
        onNodeWithTag(VIEWER).performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        waitForIdle()

        mainClock.autoAdvance = false
        onNodeWithTag(VIEWER).performTouchInput { up() }
        // An animation's first frame only sets its start time.
        mainClock.advanceTimeByFrame()
        var last = photoBottom()
        repeat(6) {
            mainClock.advanceTimeByFrame()
            val now = photoBottom()
            assertTrue(now < last, "frame $it: the photo stopped at $now")
            last = now
        }
        mainClock.autoAdvance = true
    }

    @Test
    fun aShortSheetRestingBelowTheRiseSettlesThePhotoDownOntoIt() = runSkikoComposeUiTest(size = page) {
        val edge = AdaptiveSheetEdge()
        lateinit var above: PhotoAboveSheet
        showViewer(edge, sheetHeight = 200.dp) { above = it }
        onNodeWithTag(VIEWER).performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, -20.dp.toPx())) }
            up()
        }
        waitForIdle()

        assertEquals(0f, above.lift.value)
        val sheetTop = with(density) { edge.top!!.toDp() }
        val photo = onNodeWithTag(PHOTO).getBoundsInRoot()
        assertTrue(abs((photo.top + photo.bottom).value / 2 - sheetTop.value / 2) < 1f, "the photo is centred in the room above the sheet")
    }

    @Test
    fun aDragPastWhereTheSheetRestsSettlesThePhotoDownOntoIt() = runSkikoComposeUiTest(size = page) {
        val edge = AdaptiveSheetEdge()
        lateinit var above: PhotoAboveSheet
        showViewer(edge) { above = it }
        onNodeWithTag(VIEWER).performTouchInput {
            down(center + Offset(0f, 350.dp.toPx()))
            repeat(35) { moveBy(Offset(0f, -20.dp.toPx())) }
            up()
        }
        waitForIdle()

        assertEquals(0f, above.lift.value)
        val sheetTop = with(density) { edge.top!!.toDp() }
        val photo = onNodeWithTag(PHOTO).getBoundsInRoot()
        assertTrue(photo.bottom <= sheetTop + 0.5.dp, "the photo sits above the sheet")
        assertTrue(abs((photo.top + photo.bottom).value / 2 - sheetTop.value / 2) < 1f, "the photo is centred in the room above the sheet")
    }

    @Test
    fun aSwipeThatOpensNothingLetsThePhotoBack() = runSkikoComposeUiTest(size = page) {
        lateinit var above: PhotoAboveSheet
        showViewer(AdaptiveSheetEdge(), opens = false) { above = it }
        val full = photoBottom()
        onNodeWithTag(VIEWER).performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, -20.dp.toPx())) }
            up()
        }
        waitForIdle()

        assertEquals(0f, above.lift.value)
        assertEquals(full, photoBottom())
    }

    private fun SkikoComposeUiTest.photoBottom(): Dp = onNodeWithTag(PHOTO).getBoundsInRoot().bottom

    private fun SkikoComposeUiTest.showViewer(
        edge: AdaptiveSheetEdge,
        opens: Boolean = true,
        // Taller than half the window, like the info sheet.
        sheetHeight: Dp = 500.dp,
        onAbove: (PhotoAboveSheet) -> Unit,
    ) {
        setContent {
            MaterialTheme {
                val above = remember { PhotoAboveSheet(edge).also(onAbove) }
                val scope = rememberCoroutineScope()
                var open by remember { mutableStateOf(false) }
                val pager = rememberPagerState { 1 }
                Box(
                    Modifier.fillMaxSize().testTag(VIEWER).swipeUpForInfo(
                        above.lift,
                        pager,
                        PagerDefaults.flingBehavior(state = pager),
                        canStart = { !open },
                        onSwipeUp = { upward ->
                            open = opens
                            scope.launch { above.handOver(spring(), upward) { open } }
                        },
                    ),
                ) {
                    Box(with(above) { Modifier.fillMaxSize().fitAbove(aspect = 1f) { 0f } }) {
                        Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(1f).testTag(PHOTO))
                    }
                }
                if (open) {
                    AdaptiveSheet(onDismiss = { open = false }, scrimColor = Color.Transparent, edge = edge) {
                        TextButton(onClick = { dismiss() }) { Text(CLOSE) }
                        Box(Modifier.fillMaxWidth().height(sheetHeight))
                    }
                }
            }
        }
        waitForIdle()
    }

    private companion object {
        const val VIEWER = "viewer"
        const val PHOTO = "photo"
        const val CLOSE = "Close"
    }
}
