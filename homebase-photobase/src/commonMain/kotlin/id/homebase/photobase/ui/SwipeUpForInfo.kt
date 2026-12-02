package id.homebase.photobase.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Decides at the touch slop in the Initial pass, before [pager] could take the drag for its sideways part. Only a clearly
 * sideways start is left to [pager]; any other is held, and handed to it with [fling] if it turns sideways later.
 * [lift] follows the finger, and is left where the finger let go when [onSwipeUp] opens the sheet with the release's upward
 * px/s: the caller hands it over.
 */
@Composable
internal fun Modifier.swipeUpForInfo(
    lift: Animatable<Float, AnimationVector1D>,
    pager: PagerState,
    fling: FlingBehavior,
    canStart: () -> Boolean,
    onSwipeUp: (upward: Float) -> Unit,
): Modifier {
    val currentSettle by rememberUpdatedState(MaterialTheme.motionScheme.defaultSpatialSpec<Float>())
    val currentCanStart by rememberUpdatedState(canStart)
    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val currentFling by rememberUpdatedState(fling)
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    // Outlives a restart of the gesture handler, so a handed-over fling still settles the pager.
    val pagerScope = rememberCoroutineScope()
    return pointerInput(lift, pager, forward) {
        val distance = SWIPE_UP_DISTANCE.toPx()
        val flingVelocity = SWIPE_UP_FLING_VELOCITY.toPx()
        coroutineScope {
            var lastTapUp: Long? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                if (!currentCanStart()) return@awaitEachGesture
                // A second tap is the image's: held and dragged, it zooms.
                if (lastTapUp?.let { down.uptimeMillis - it < viewConfiguration.doubleTapTimeoutMillis } == true) return@awaitEachGesture
                val velocity = VelocityTracker().apply { addPointerInputChange(down) }
                var moved: Offset
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (!change.pressed && !change.isConsumed && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                        lastTapUp = change.uptimeMillis
                    }
                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                    velocity.addPointerInputChange(change)
                    moved = change.position - down.position
                    // The pager takes a move whose sideways part alone is a slop, in this event's Main pass: decide before it.
                    if (abs(moved.x) < viewConfiguration.touchSlop) {
                        // Content that drags from its first move, like a seek bar, keeps the drag.
                        awaitPointerEvent(PointerEventPass.Final)
                        if (change.isConsumed) return@awaitEachGesture
                    }
                    if (moved.getDistance() > viewConfiguration.touchSlop) {
                        if (-moved.y <= abs(moved.x) * CLEARLY_SIDEWAYS) return@awaitEachGesture
                        change.consume()
                        break
                    }
                }
                val start = lift.value
                var released = false
                // Mouse drags never page: the pager's own drag ignores the mouse too.
                var judged = down.type == PointerType.Mouse
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1) break
                    // A cancelled gesture's last event comes already consumed; a real release doesn't.
                    released = !change.pressed && !change.isConsumed
                    velocity.addPointerInputChange(change)
                    if (change.pressed) change.consume()
                    moved = change.position - down.position
                    // A quick flick can lift off before the hand-over distance: its release judges it. A cancel doesn't.
                    if (!judged && (released || change.pressed && moved.getDistance() > HAND_OVER_SLOPS * viewConfiguration.touchSlop)) {
                        judged = true
                        if (abs(moved.x) > abs(moved.y)) {
                            Logger.i(tag = VIEWER_LOG) { "swipe-up handed a drag to the pager: moved $moved, released $released" }
                            launch { lift.animateTo(0f, currentSettle) }
                            dragPager(pagerScope, down.id, moved.x, released, velocity, forward, pager, currentFling)
                            return@awaitEachGesture
                        }
                    }
                    if (!change.pressed) break
                    launch { lift.snapTo((start + moved.y).coerceAtMost(0f)) }
                }
                val risen = -moved.y
                val upward = -velocity.cappedVelocity(viewConfiguration.maximumFlingVelocity).y
                val flung = upward > flingVelocity && risen > distance / 4
                if (released && risen > abs(moved.x) && (flung || (risen > distance && upward > -flingVelocity))) {
                    currentOnSwipeUp(upward)
                } else {
                    Logger.i(tag = VIEWER_LOG) { "swipe-up held a drag and let it go: moved $moved, upward $upward, released $released" }
                    launch { lift.animateTo(0f, currentSettle) }
                }
            }
        }
    }
}

/** Scrolls [pager] with the finger from [travelledX], then flings it as the pager's own drag would; a cancel settles it in place. */
private suspend fun AwaitPointerEventScope.dragPager(
    scope: CoroutineScope,
    pointer: PointerId,
    travelledX: Float,
    ended: Boolean,
    velocity: VelocityTracker,
    forward: Float,
    pager: PagerState,
    fling: FlingBehavior,
) {
    val deltas = Channel<Float>(Channel.UNLIMITED)
    var releaseVelocity = 0f
    scope.launch {
        pager.scroll(MutatePriority.UserInput) {
            for (delta in deltas) scrollBy(delta)
            with(fling) { performFling(releaseVelocity) }
        }
    }
    val flung = { velocity.cappedVelocity(viewConfiguration.maximumFlingVelocity).x * forward }
    deltas.trySend(travelledX * forward)
    if (ended) releaseVelocity = flung()
    try {
        while (!ended) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == pointer } ?: break
            if (event.changes.count { it.pressed } > 1) break
            velocity.addPointerInputChange(change)
            if (!change.pressed) {
                if (!change.isConsumed) releaseVelocity = flung()
                break
            }
            deltas.trySend((change.position.x - change.previousPosition.x) * forward)
            change.consume()
        }
    } finally {
        deltas.close()
    }
}

// The cap the pager's own drag puts on a fling.
private fun VelocityTracker.cappedVelocity(max: Float): Velocity = calculateVelocity(Velocity(max, max))

private val SWIPE_UP_DISTANCE = 64.dp

// The pager's own fling threshold.
private val SWIPE_UP_FLING_VELOCITY = 400.dp

// tan 30°: a start this flat goes to the pager at once.
private const val CLEARLY_SIDEWAYS = 0.58f

private const val HAND_OVER_SLOPS = 2
