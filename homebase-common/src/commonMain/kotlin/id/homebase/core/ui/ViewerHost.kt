package id.homebase.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import id.homebase.core.widget.ScreenBackHandler
import kotlin.reflect.KClass

/**
 * Swaps [screen] for the full-screen [viewer] in one shared-transition layout, so a tile can fly into it. [screen]
 * leaves composition meanwhile: only its `rememberSaveable` state survives. Back closes the viewer, after any
 * handler the viewer registers itself, and is off while the viewer fades out, so a second Back reaches the screen.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun <T : Any> ViewerHost(
    open: T?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewer: @Composable (T, SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
    screen: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
) {
    val screenState = rememberSaveableStateHolder()
    // On the item's kind alone: an item that changed mid-flight would restart the transition and drop the screen.
    val kind = open?.let { it::class }
    val last = remember { mutableMapOf<KClass<*>, T>() }
    SideEffect { if (open != null) last[open::class] = open }
    SharedTransitionLayout(modifier) {
        AnimatedContent(
            targetState = kind,
            transitionSpec = { viewerOverScreen(opening = targetState != null) },
        ) { shownKind ->
            if (shownKind == null) {
                // The key must be a type an Android Bundle can hold: Android alone crashes on any other.
                screenState.SaveableStateProvider("screen") { screen(this@SharedTransitionLayout, this) }
            } else {
                ViewerPresence.TakeWindow()
                ScreenBackHandler(enabled = transition.targetState == EnterExitState.Visible, onBack = onClose)
                // Fading out, it keeps the last item of its kind.
                viewer(open?.takeIf { it::class == shownKind } ?: last.getValue(shownKind), this@SharedTransitionLayout, this)
                DisposableEffect(shownKind) { onDispose { last -= shownKind } }
            }
        }
    }
}
