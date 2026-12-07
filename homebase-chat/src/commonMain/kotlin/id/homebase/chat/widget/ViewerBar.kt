package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A bar over a full-screen viewer. While the viewer is [waiting] (its picture is flying in or out) the bar isn't
 * there: the flying picture is drawn above the viewer, so a bar shown then shows through, vanishes under it, then returns.
 */
@Composable
fun ViewerBar(
    visible: Boolean,
    waiting: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition = fadeIn() + slideInVertically(),
    exit: ExitTransition = fadeOut() + slideOutVertically(),
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(visible && !waiting, modifier, enter, exit) {
        // Gone at once, not fading: a close can start while it's still coming in, and it would fly with the viewer.
        if (!waiting) content()
    }
}
