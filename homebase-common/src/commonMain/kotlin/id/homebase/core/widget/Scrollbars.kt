package id.homebase.core.widget

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Draws a draggable vertical scrollbar over the content of [state], aligned by [modifier] inside the surrounding box.
 * Its thumb takes the theme's onSurface colour, so it shows on light and dark themes alike.
 * Drawn on desktop only; Android, iOS and web draw nothing.
 */
@Composable
expect fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: LazyGridState)

/** [HomebaseVerticalScrollbar] for a lazy list: drawn on desktop only. */
@Composable
expect fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: LazyListState)

/** [HomebaseVerticalScrollbar] for a scrolling column: drawn on desktop only. */
@Composable
expect fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: ScrollState)

@Composable
fun ScrollbarLazyColumn(modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(), content: LazyListScope.() -> Unit) {
    Box(modifier) {
        LazyColumn(Modifier.fillMaxWidth(), state, content = content)
        // Sized to the list: fillMaxHeight on the bar itself would stretch a short list to its height limit.
        Box(Modifier.matchParentSize()) { HomebaseVerticalScrollbar(Modifier.align(Alignment.CenterEnd).fillMaxHeight(), state) }
    }
}
