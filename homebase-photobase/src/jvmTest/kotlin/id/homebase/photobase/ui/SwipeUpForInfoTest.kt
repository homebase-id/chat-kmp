package id.homebase.photobase.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.github.panpf.zoomimage.compose.rememberZoomState
import com.github.panpf.zoomimage.compose.zoom.ZoomableState
import com.github.panpf.zoomimage.compose.zoom.zoom
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SwipeUpForInfoTest {
    private class Viewer(val pager: PagerState, val lift: Animatable<Float, *>, val zoomable: ZoomableState, val opened: () -> Int)

    private fun ComposeUiTest.showPager(zoomedTo: Float? = null, page: Modifier = Modifier, direction: LayoutDirection = LayoutDirection.Ltr): Viewer {
        lateinit var viewer: Viewer
        var opened = 0
        setContent {
            val pager = rememberPagerState { 3 }
            val lift = remember { Animatable(0f) }
            val zoomState = rememberZoomState()
            if (zoomedTo != null) {
                LaunchedEffect(Unit) {
                    snapshotFlow { zoomState.zoomable.containerSize }.first { it != IntSize.Zero }
                    zoomState.zoomable.scale(zoomedTo)
                }
            }
            viewer = Viewer(pager, lift, zoomState.zoomable) { opened }
            CompositionLocalProvider(LocalLayoutDirection provides direction) { Box(Modifier.size(400.dp, 800.dp)) {
                HorizontalPager(
                    pager,
                    Modifier.fillMaxSize().testTag("viewer").swipeUpForInfo(
                        lift,
                        pager,
                        PagerDefaults.flingBehavior(state = pager),
                        canStart = { zoomState.zoomable.userTransform.scaleX <= 1.01f && !pager.isScrollInProgress },
                        onSwipeUp = { opened++ },
                    ),
                    pageSpacing = 24.dp,
                ) { index ->
                    Box(if (index == 0) Modifier.fillMaxSize().zoom(zoomState.zoomable).then(page) else Modifier.fillMaxSize())
                }
            } }
        }
        waitForIdle()
        return viewer
    }

    @Test
    fun theLiftFollowsTheFingerAndIsLeftForTheSheetWhenInfoOpens() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        waitForIdle()
        val lifted = viewer.lift.value
        assertTrue(lifted < 0f)
        onNodeWithTag("viewer").performTouchInput { up() }
        waitForIdle()
        assertEquals(lifted, viewer.lift.value)
        assertEquals(1, viewer.opened())
    }

    @Test
    fun aShortSlowLiftSpringsBackWithoutInfo() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            swipe(center, center + Offset(0f, -40.dp.toPx()), durationMillis = 1000)
        }
        waitForIdle()
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.opened())
    }

    @Test
    fun aMouseDragUpOpensInfo() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(2.dp.toPx(), -20.dp.toPx())) }
            release()
        }
        waitForIdle()
        assertEquals(0, viewer.pager.currentPage)
        assertEquals(1, viewer.opened())
    }

    @Test
    fun aDragOnAZoomedPhotoPansItAndLeavesInfo() = runComposeUiTest {
        val viewer = showPager(zoomedTo = 3f)
        val before = viewer.zoomable.transform.offset
        onNodeWithTag("viewer").performTouchInput {
            swipe(center, center + Offset(0f, -200.dp.toPx()), durationMillis = 300)
        }
        waitForIdle()
        assertNotEquals(before, viewer.zoomable.transform.offset)
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.opened())
    }

    @Test
    fun aDoubleTapHeldAndDraggedUpIsLeftToTheImage() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            click(center)
            advanceEventTime(100)
            down(center)
            repeat(10) { moveBy(Offset(0f, -20.dp.toPx())) }
            up()
        }
        waitForIdle()
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.opened())
    }

    @Test
    fun aSeekBarKeepsADragThatStartsUpward() = runComposeUiTest {
        var seeks = 0
        // Like the desktop player's seek bar: it takes the press and every move in the Main pass.
        val seekBar = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown().consume()
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    seeks++
                } while (event.changes.any { it.pressed })
            }
        }
        val viewer = showPager(page = seekBar)
        onNodeWithTag("viewer").performTouchInput {
            swipe(center, center + Offset(20.dp.toPx(), -200.dp.toPx()), durationMillis = 300)
        }
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            moveBy(Offset(10.dp.toPx(), -100.dp.toPx()))
            up()
        }
        waitForIdle()
        assertTrue(seeks > 2)
        assertEquals(0, viewer.opened())
    }

    @Test
    fun aDragThatCurvesOffSidewaysTurnsThePage() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(-8.dp.toPx(), -14.dp.toPx())) }
            repeat(10) { moveBy(Offset(-25.dp.toPx(), -7.dp.toPx())) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0f, viewer.lift.value)
        assertEquals(1, viewer.pager.settledPage)
    }

    @Test
    fun aFlickThatStartsWithAnUpwardArcTurnsThePage() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(Offset(width * 0.75f, height * 0.5f))
            repeat(2) { moveBy(Offset(-6.dp.toPx(), -10.dp.toPx()), delayMillis = 8) }
            repeat(4) { moveBy(Offset(-35.dp.toPx(), -2.dp.toPx()), delayMillis = 16) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(1, viewer.pager.settledPage)
    }

    @Test
    fun aSwipeUpThatStartsALittleSidewaysOpensInfo() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(8.dp.toPx(), -6.dp.toPx()), delayMillis = 8) }
            repeat(8) { moveBy(Offset(1.dp.toPx(), -20.dp.toPx()), delayMillis = 16) }
            up()
        }
        waitForIdle()
        assertEquals(1, viewer.opened())
        assertEquals(0, viewer.pager.settledPage)
    }

    @Test
    fun aQuickDiagonalFlickReleasedBeforeTheHandOverTurnsThePage() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(Offset(width * 0.75f, height * 0.5f))
            // Past the swipe-up's slop, short of the pager's sideways one; the rest of the flick comes with the release.
            moveBy(Offset(-15.dp.toPx(), -12.dp.toPx()), delayMillis = 16)
            advanceEventTime(16)
            updatePointerBy(0, Offset(-40.dp.toPx(), -4.dp.toPx()))
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0f, viewer.lift.value)
        assertEquals(1, viewer.pager.settledPage)
    }

    @Test
    fun inRightToLeftAFlickRightThatStartsWithAnUpwardArcTurnsThePage() = runComposeUiTest {
        val viewer = showPager(direction = LayoutDirection.Rtl)
        onNodeWithTag("viewer").performTouchInput {
            down(Offset(width * 0.25f, height * 0.5f))
            repeat(2) { moveBy(Offset(6.dp.toPx(), -10.dp.toPx()), delayMillis = 8) }
            repeat(4) { moveBy(Offset(35.dp.toPx(), -2.dp.toPx()), delayMillis = 16) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(1, viewer.pager.settledPage)
    }

    @Test
    fun aCancelledHeldDragLeavesThePagerAlone() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(-6.dp.toPx(), -10.dp.toPx())) }
            cancel()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.pager.settledPage)
        assertFalse(viewer.pager.isScrollInProgress)
    }

    @Test
    fun aSteepSwipeUpWhoseFirstMoveIsASlopSidewaysOpensInfo() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            // The pager would take this move for its sideways part alone.
            moveBy(Offset(-20.dp.toPx(), -36.dp.toPx()), delayMillis = 16)
            repeat(6) { moveBy(Offset(-4.dp.toPx(), -25.dp.toPx()), delayMillis = 16) }
            up()
        }
        waitForIdle()
        assertEquals(1, viewer.opened())
        assertEquals(0, viewer.pager.settledPage)
        assertEquals(0f, viewer.pager.currentPageOffsetFraction)
    }

    @Test
    fun aClearlySidewaysFlickIsThePagersFromTheStart() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(Offset(width * 0.75f, height * 0.5f))
            repeat(4) { moveBy(Offset(-35.dp.toPx(), -10.dp.toPx()), delayMillis = 16) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(1, viewer.pager.settledPage)
    }

    @Test
    fun aSlowHandedOverDragShortOfHalfAPageSpringsBack() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(-6.dp.toPx(), -10.dp.toPx()), delayMillis = 100) }
            repeat(4) { moveBy(Offset(-15.dp.toPx(), 0f), delayMillis = 100) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0, viewer.pager.settledPage)
        assertEquals(0f, viewer.pager.currentPageOffsetFraction)
    }

    @Test
    fun theReleaseStillReachesThePager() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(Offset(width * 0.75f, height * 0.5f))
            repeat(2) { moveBy(Offset(-6.dp.toPx(), -10.dp.toPx())) }
            repeat(6) { moveBy(Offset(-40.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(1, viewer.pager.settledPage)
        assertFalse(viewer.pager.gestureInProgress())
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, -20.dp.toPx())) }
            up()
        }
        waitForIdle()
        assertEquals(1, viewer.opened())
        assertFalse(viewer.pager.gestureInProgress())
    }

    @Test
    fun aSwipeUpThatSweepsSidewaysLateSpringsBackWithoutTurningThePage() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, -15.dp.toPx())) }
            repeat(10) { moveBy(Offset(-16.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.pager.settledPage)
    }

    @Test
    fun aMouseDragIsNeverHandedToThePager() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performMouseInput {
            moveTo(center)
            press()
            repeat(2) { moveBy(Offset(-6.dp.toPx(), -10.dp.toPx())) }
            repeat(6) { moveBy(Offset(-40.dp.toPx(), 0f)) }
            release()
        }
        waitForIdle()
        assertEquals(0, viewer.opened())
        assertEquals(0, viewer.pager.settledPage)
    }

    @Test
    fun aSecondFingerEndsTheLiftWithoutInfo() = runComposeUiTest {
        val viewer = showPager()
        onNodeWithTag("viewer").performTouchInput {
            down(0, center)
            repeat(5) { moveBy(0, Offset(0f, -20.dp.toPx())) }
            down(1, center + Offset(100.dp.toPx(), 0f))
            repeat(5) { moveBy(0, Offset(0f, -20.dp.toPx())) }
            up(1)
            up(0)
        }
        waitForIdle()
        assertEquals(0f, viewer.lift.value)
        assertEquals(0, viewer.opened())
    }

    // Internal to foundation: the pager only learns a drag ended from the release, which it reads in the Initial pass too.
    private fun PagerState.gestureInProgress(): Boolean =
        javaClass.methods.firstOrNull { it.name.startsWith("isGestureInProgress") }
            ?.invoke(this) as? Boolean ?: error("Compose's PagerState no longer has isGestureInProgress: find what replaced it")
}
