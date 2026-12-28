package id.homebase.core.ui.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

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

/** [navSharedElement] for an item of a scrolling list: coming back, it slides under the bars that cut the item off instead of over them. */
@Composable
fun Modifier.navSharedListElement(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val visibility = LocalNavAnimatedVisibilityScope.current ?: return this
    val clip = remember { CutOffClip() }
    return with(shared) {
        this@navSharedListElement
            .onPlaced { clip.item = it }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    clip.root = lookaheadScopeCoordinates
                    placeable.place(0, 0)
                }
            }
            .sharedElement(rememberSharedContentState(key), visibility, clipInOverlayDuringTransition = clip)
    }
}

private class CutOffClip : SharedTransitionScope.OverlayClip {
    var root: LayoutCoordinates? = null
    var item: LayoutCoordinates? = null

    override fun getClipPath(sharedContentState: SharedTransitionScope.SharedContentState, bounds: Rect, layoutDirection: LayoutDirection, density: Density): Path? {
        val root = root?.takeIf { it.isAttached } ?: return null
        val item = item?.takeIf { it.isAttached } ?: return null
        val whole = root.localBoundingBoxOf(item, clipBounds = false)
        val visible = root.localBoundingBoxOf(item, clipBounds = true)
        if (visible.isEmpty) return null
        return Path().apply {
            addRect(
                Rect(
                    left = 0f,
                    top = if (visible.top > whole.top) visible.top else 0f,
                    right = root.size.width.toFloat(),
                    bottom = if (visible.bottom < whole.bottom) visible.bottom else root.size.height.toFloat(),
                ),
            )
        }
    }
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

/**
 * Like [navSharedBounds] but with no crossfade: the [onTop] side covers the other while it grows or shrinks. For a screen
 * that, cropped to the element's bounds, looks like the element, where a crossfade would show the two misaligned.
 */
@Composable
fun Modifier.navSharedCover(key: Any, onTop: Boolean): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val visibility = LocalNavAnimatedVisibilityScope.current ?: return this
    return with(shared) {
        this@navSharedCover.sharedBounds(
            rememberSharedContentState(key),
            visibility,
            // Not None: the bounds only grow while the enter or exit runs, so it fades by an invisible step.
            enter = fadeIn(initialAlpha = HiddenFadeAlpha),
            exit = fadeOut(targetAlpha = HiddenFadeAlpha),
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Crop),
            zIndexInOverlay = if (onTop) 1f else 0f,
        )
    }
}

private const val HiddenFadeAlpha = 0.99f
