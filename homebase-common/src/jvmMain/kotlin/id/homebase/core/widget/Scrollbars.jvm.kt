package id.homebase.core.widget

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(
    modifier: Modifier,
    state: LazyGridState
) {
    VerticalScrollbar(
        modifier = modifier,
        adapter = rememberScrollbarAdapter(state),
        style = themedScrollbarStyle(),
    )
}

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(
    modifier: Modifier,
    state: LazyListState
) {
    VerticalScrollbar(
        modifier = modifier,
        adapter = rememberScrollbarAdapter(state),
        style = themedScrollbarStyle(),
    )
}

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(
    modifier: Modifier,
    state: ScrollState
) {
    VerticalScrollbar(
        modifier = modifier,
        adapter = rememberScrollbarAdapter(state),
        style = themedScrollbarStyle(),
    )
}

// Compose Desktop's default thumb is black, which vanishes on a dark theme.
@Composable
private fun themedScrollbarStyle(): ScrollbarStyle {
    val thumb = MaterialTheme.colorScheme.onSurface
    return LocalScrollbarStyle.current.copy(unhoverColor = thumb.copy(alpha = 0.3f), hoverColor = thumb.copy(alpha = 0.6f))
}
