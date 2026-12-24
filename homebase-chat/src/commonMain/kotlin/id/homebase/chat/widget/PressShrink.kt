package id.homebase.chat.widget

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import id.homebase.api.isAndroid
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos

internal const val PRESS_SHRINK_SCALE = 0.95f
internal const val PRESS_SHRINK_DELAY_MS = 100L

// ViewPropertyAnimator's default: 300 ms, AccelerateDecelerateInterpolator.
private val accelerateDecelerate = Easing { (cos((it + 1) * PI) / 2 + 0.5).toFloat() }
private val pressShrinkSpec = tween<Float>(durationMillis = 300, easing = accelerateDecelerate)

/**
 * Signal Android's long-press feedback: shrinks to [PRESS_SHRINK_SCALE] [PRESS_SHRINK_DELAY_MS] after
 * the finger goes down, and back on release or once the finger moves past touch slop (a scroll or
 * swipe took over). Only observes, never consumes. Android only, as in Signal; iOS has none.
 */
internal fun Modifier.shrinkWhilePressed(
    scale: Animatable<Float, AnimationVector1D>,
    enabled: Boolean,
): Modifier {
    if (!enabled || !isAndroid()) return this
    return pointerInput(scale) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val shrink = launch {
                    delay(PRESS_SHRINK_DELAY_MS)
                    scale.animateTo(PRESS_SHRINK_SCALE, pressShrinkSpec)
                }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.none { it.pressed }) break
                    val moved = event.changes.any {
                        (it.position - down.position).getDistance() > viewConfiguration.touchSlop
                    }
                    if (moved) break
                }
                shrink.cancel()
                launch { scale.animateTo(1f, pressShrinkSpec) }
            }
        }
    }.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
