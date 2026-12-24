package id.homebase.chat.widget

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PressShrinkTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var scale: Animatable<Float, *>
    private var taps = 0
    private var longPresses = 0
    private val target get() = rule.onNodeWithTag("target")

    @OptIn(ExperimentalFoundationApi::class)
    private fun showTarget() {
        rule.setContent {
            val pressScale = remember { Animatable(1f) }
            scale = pressScale
            Box(
                Modifier.shrinkWhilePressed(pressScale, enabled = true)
                    .size(100.dp)
                    .testTag("target")
                    .combinedClickable(onClick = { taps++ }, onLongClick = { longPresses++ }),
            )
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    @Test
    fun holdingShrinksAfterTheDelayAndReleaseRestores() {
        showTarget()
        target.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(PRESS_SHRINK_DELAY_MS - 20)
        assertEquals(1f, scale.value, 0.001f)
        rule.mainClock.advanceTimeBy(400)
        assertEquals(PRESS_SHRINK_SCALE, scale.value, 0.001f)
        target.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(1f, scale.value, 0.001f)
    }

    @Test
    fun movingPastTouchSlopRestores() {
        showTarget()
        target.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(250)
        assertTrue(scale.value < 1f)
        target.performTouchInput { moveBy(Offset(0f, 100f)) }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(1f, scale.value, 0.001f)
        target.performTouchInput { up() }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aMousePressDoesNotShrink() {
        showTarget()
        target.performMouseInput { press() }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(1f, scale.value, 0.001f)
        target.performMouseInput { release() }
    }

    @Test
    fun tapAndLongPressUnderTheShrinkStillFire() {
        showTarget()
        rule.mainClock.autoAdvance = true
        target.performTouchInput { click(center) }
        rule.waitForIdle()
        target.performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, taps)
        assertEquals(1, longPresses)
    }

    @Test
    fun aStillFingerAtTheEdgeStillLongPresses() {
        showTarget()
        target.performTouchInput { down(Offset(width - 2f, centerY)) }
        rule.mainClock.advanceTimeBy(350)
        target.performTouchInput { moveBy(Offset(0f, 1f)) }
        rule.mainClock.advanceTimeBy(500)
        target.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(1, longPresses)
    }
}
