package id.homebase.core.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import id.homebase.core.HomebaseConstants

/**
 * A full-screen viewer opening over a screen, or closing back to it. Only the viewer fades: the screen stays opaque
 * under it, so the two never show through each other, nor the window through both (a white flash in light mode).
 * [fade] runs on the flight's clock, or the photo's two ends fade out of step with the morph.
 */
fun <S> AnimatedContentTransitionScope<S>.viewerOverScreen(
    opening: Boolean,
    fade: FiniteAnimationSpec<Float> = tween(HomebaseConstants.Animation.CHAT_IMAGE_FULL_SCREEN_TRANSITION_DURATION),
): ContentTransform = if (opening) {
    ContentTransform(fadeIn(fade), ExitTransition.KeepUntilTransitionsFinished, targetContentZIndex = 1f, sizeTransform = null)
} else {
    // Under the viewer: a photo whose tile isn't on screen yet flies in no overlay, and an opaque screen above would cut it.
    ContentTransform(EnterTransition.None, fadeOut(fade), targetContentZIndex = -1f, sizeTransform = null)
}

/** Fully entered and staying. Not isRunning: on the open's first frame it isn't running yet. */
val Transition<EnterExitState>.landed: Boolean
    get() = currentState == EnterExitState.Visible && targetState == EnterExitState.Visible
