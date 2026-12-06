package id.homebase.core.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import id.homebase.core.HomebaseConstants

/** Only the viewer fades, over an opaque screen: a crossfade shows the window through both, a white flash in light mode. */
fun <S> AnimatedContentTransitionScope<S>.viewerOverScreen(opening: Boolean): ContentTransform {
    // The flight's clock, so the viewer's fade ends as the photo lands.
    val fade = tween<Float>(HomebaseConstants.Animation.CHAT_IMAGE_FULL_SCREEN_TRANSITION_DURATION)
    return if (opening) {
        ContentTransform(fadeIn(fade), ExitTransition.KeepUntilTransitionsFinished, targetContentZIndex = 1f, sizeTransform = null)
    } else {
        // Under the viewer: a photo whose tile isn't on screen yet flies in no overlay, and an opaque screen above would cut it.
        // Kept until the flight has landed, however long: its copy of the photo is the only one drawn.
        ContentTransform(EnterTransition.None, fadeOut(fade) + ExitTransition.KeepUntilTransitionsFinished, targetContentZIndex = -1f, sizeTransform = null)
    }
}
