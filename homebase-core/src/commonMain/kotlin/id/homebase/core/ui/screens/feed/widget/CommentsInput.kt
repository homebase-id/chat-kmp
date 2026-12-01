package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

// Esc for the comment rows: a hover-opened reaction picker can't take keys itself.
internal class CommentsInput {
    var hasFocus = false
    var escape: (() -> Unit)? = null
    // Takes focus for Esc when nothing in the comments holds it.
    val sink = FocusRequester()
}

internal val LocalCommentsInput = staticCompositionLocalOf<CommentsInput?> { null }

@Composable
internal fun CommentsInputHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val input = remember { CommentsInput() }
    CompositionLocalProvider(LocalCommentsInput provides input) {
        Box(
            modifier
                .onFocusChanged { input.hasFocus = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    val close = input.escape
                    if (close != null && event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                        close()
                        true
                    } else {
                        false
                    }
                },
        ) {
            content()
            // Out of Tab order unless a hover picker is open.
            Box(Modifier.focusProperties { canFocus = input.escape != null }.focusRequester(input.sink).focusable())
        }
    }
}
