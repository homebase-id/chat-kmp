package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.util.formatTimeAgo
import id.homebase.resources.MR
import id.homebase.resources.location_find_battery
import id.homebase.resources.location_find_battery_cd
import id.homebase.resources.location_find_last_seen
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource

@Composable
fun LastSeenRow(lastFix: BufferedLocationPoint, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(
                MR.string.location_find_last_seen,
                formatTimeAgo(Instant.fromEpochMilliseconds(lastFix.t)),
            ),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        lastFix.bat?.let { battery ->
            Icon(
                imageVector = Icons.Outlined.BatteryStd,
                contentDescription = stringResource(MR.string.location_find_battery_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(MR.string.location_find_battery, battery),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
