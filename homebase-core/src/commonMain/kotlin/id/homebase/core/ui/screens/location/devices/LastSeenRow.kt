package id.homebase.core.ui.screens.location.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.util.formatTimestamp
import id.homebase.resources.MR
import id.homebase.resources.location_find_battery
import id.homebase.resources.location_find_last_seen
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource

/** "Last seen 1:46 PM" with the battery at that fix on the end, when the fix recorded one. */
@Composable
fun LastSeenRow(lastFix: BufferedLocationPoint, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(
                MR.string.location_find_last_seen,
                formatTimestamp(Instant.fromEpochMilliseconds(lastFix.t)),
            ),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        lastFix.bat?.let { battery ->
            Text(
                text = stringResource(MR.string.location_find_battery, "$battery%"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
