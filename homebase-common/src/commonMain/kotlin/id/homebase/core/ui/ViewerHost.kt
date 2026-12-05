package id.homebase.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.core.widget.ScreenBackHandler

/**
 * A screen and the full-screen viewer that opens over it, in one shared-transition layout so a tile can fly into
 * the viewer. The viewer replaces [screen], which leaves composition: state the screen must keep across a close is
 * hoisted above this. The viewer takes the window. Back closes it, and is off while it fades out, so a second Back
 * reaches the screen.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun <T : Any> ViewerHost(
    open: T?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    // Items with the same key share one viewer, which stays composed as they change.
    viewerKey: (T) -> Any = { Unit },
    viewer: @Composable (T, SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
    screen: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
) {
    SharedTransitionLayout(modifier) {
        AnimatedContent(
            targetState = open,
            contentKey = { it?.let(viewerKey) },
            transitionSpec = { viewerOverScreen(opening = targetState != null) },
        ) { item ->
            if (item == null) {
                screen(this@SharedTransitionLayout, this)
            } else {
                ViewerPresence.TakeWindow()
                ScreenBackHandler(enabled = transition.targetState == EnterExitState.Visible, onBack = onClose)
                viewer(item, this@SharedTransitionLayout, this)
            }
        }
    }
}
