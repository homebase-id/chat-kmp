package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.client.location.WebMercator
import id.homebase.api.sync.database.BufferedLocationPoint

// About 8 km across: the area around the last fix, not its street.
private const val EMPTY_HALF_SPAN = 1e-4

/** The unit-space box a map with nothing to show fits to, centred on [fix]. */
internal fun emptyMapBbox(fix: BufferedLocationPoint): DoubleArray {
    val (x, y) = WebMercator.latLonToUnit(fix.lat, fix.lon)
    return doubleArrayOf(x - EMPTY_HALF_SPAN, y - EMPTY_HALF_SPAN, x + EMPTY_HALF_SPAN, y + EMPTY_HALF_SPAN)
}

/** An empty-state message laid on a map, on a container of its own so it reads over any tile. */
@Composable
internal fun MapEmptyMessage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.padding(16.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}
