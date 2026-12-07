package id.homebase.core.widget

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: LazyGridState) =
    ThemedScrollbar(modifier, rememberScrollbarAdapter(state))

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: LazyListState) =
    ThemedScrollbar(modifier, rememberScrollbarAdapter(state))

@Composable
actual fun BoxScope.HomebaseVerticalScrollbar(modifier: Modifier, state: ScrollState) =
    ThemedScrollbar(modifier, rememberScrollbarAdapter(state))

@Composable
private fun ThemedScrollbar(modifier: Modifier, adapter: ScrollbarAdapter) {
    // Compose Desktop's default thumb is black, which vanishes on a dark theme.
    val thumb = MaterialTheme.colorScheme.onSurface
    VerticalScrollbar(
        adapter = adapter,
        modifier = modifier,
        style = LocalScrollbarStyle.current.copy(unhoverColor = thumb.copy(alpha = 0.3f), hoverColor = thumb.copy(alpha = 0.6f)),
    )
}
