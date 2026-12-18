package id.homebase.core.ui.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale

// What a screen needs to keep a piece of itself still across a NavHost transition (a shared element).
val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

val LocalNavAnimatedVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** Keeps this element still across a NavHost transition against the same [key] on the other route. */
@Composable
fun Modifier.navSharedElement(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val visibility = LocalNavAnimatedVisibilityScope.current ?: return this
    return with(shared) { this@navSharedElement.sharedElement(rememberSharedContentState(key), visibility) }
}

/** Grows from, or shrinks into, the element with the same [key] on the other route, fading one into the other. */
@Composable
fun Modifier.navSharedBounds(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val visibility = LocalNavAnimatedVisibilityScope.current ?: return this
    return with(shared) {
        this@navSharedBounds.sharedBounds(rememberSharedContentState(key), visibility, resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Crop))
    }
}
