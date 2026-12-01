package id.homebase.photobase.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A drag that starts within 45° of straight up lifts the page by [lift] and, let go far enough up or flung up, calls
 * [onSwipeUp]; any other drag is left to the content and the pager. The direction is decided at the pointer slop in
 * the Initial pass, before a pager around the page could take the drag for its sideways part.
 */
@Composable
internal fun Modifier.swipeUpForInfo(
    lift: Animatable<Float, AnimationVector1D>,
    canStart: () -> Boolean,
    onSwipeUp: () -> Unit,
): Modifier {
    val settle = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val currentCanStart by rememberUpdatedState(canStart)
    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    return pointerInput(lift) {
        val distance = SWIPE_UP_DISTANCE.toPx()
        val flingVelocity = SWIPE_UP_FLING_VELOCITY.toPx()
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!currentCanStart()) return@awaitEachGesture
                // Compose's own drag slop, so the pager can't reach its slop first: a mouse's is 1/144 of touch's.
                val slop = if (down.type == PointerType.Mouse) viewConfiguration.touchSlop / 144 else viewConfiguration.touchSlop
                val velocity = VelocityTracker().apply { addPointerInputChange(down) }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                    velocity.addPointerInputChange(change)
                    val moved = change.position - down.position
                    if (moved.getDistance() > slop) {
                        if (-moved.y <= abs(moved.x)) return@awaitEachGesture
                        change.consume()
                        break
                    }
                }
                var risen = 0f
                var released = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    event.changes.forEach { it.consume() }
                    velocity.addPointerInputChange(change)
                    if (!change.pressed) {
                        released = true
                        break
                    }
                    risen = (down.position.y - change.position.y).coerceAtLeast(0f)
                    launch { lift.snapTo(-risen * SWIPE_UP_FOLLOW) }
                }
                val upward = -velocity.calculateVelocity().y
                if (released && (upward > flingVelocity || (risen > distance && upward > -flingVelocity))) currentOnSwipeUp()
                launch { lift.animateTo(0f, settle) }
            }
        }
    }
}

private val SWIPE_UP_DISTANCE = 64.dp

// The pager's own fling threshold.
private val SWIPE_UP_FLING_VELOCITY = 400.dp

// The page moves half as far as the finger.
private const val SWIPE_UP_FOLLOW = 0.5f
