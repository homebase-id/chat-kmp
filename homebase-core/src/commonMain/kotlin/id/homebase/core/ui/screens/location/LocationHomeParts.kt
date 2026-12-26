package id.homebase.core.ui.screens.location

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.core.ui.navigation.navSharedBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.location.history.DeviceTrace
import id.homebase.core.ui.screens.location.history.LocationTraceCanvas
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.location_dashboard_empty_today
import id.homebase.resources.location_dashboard_history_section
import id.homebase.resources.location_home_last_positions
import id.homebase.resources.location_home_today
import id.homebase.resources.location_label
import id.homebase.resources.location_tile_badge_count
import id.homebase.resources.location_tile_off
import id.homebase.resources.location_tile_on
import org.jetbrains.compose.resources.stringResource

/** Today's traces, or with none yet, where each of the owner's devices was last seen. */
@Composable
internal fun HomeMapCard(
    uiState: LocationUiState,
    fetchTile: suspend (zoom: Int, x: Int, y: Int) -> ByteArray?,
    sharedTransition: Boolean,
    onClick: () -> Unit,
    onSyncAgain: () -> Unit = {},
) {
    val idle = uiState.todayTraces.isEmpty()
    val lastPositions = remember(uiState.devices) {
        uiState.devices.mapNotNull { device ->
            device.lastFix?.let { DeviceTrace(device.deviceId, listOf(listOf(it))) }
        }
    }
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().then(if (sharedTransition) Modifier.navSharedBounds(LocationMapCardKey) else Modifier),
    ) {
        val mapModifier = Modifier.fillMaxWidth().height(180.dp).clipToBounds()
        if (uiState.historyUnknown) {
            Box(mapModifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                FirstSyncScreen(uiState.firstSync, MR.string.location_label, onSyncAgain)
            }
        } else if (idle && lastPositions.isEmpty()) {
            Box(mapModifier.background(MaterialTheme.colorScheme.surfaceContainerHighest))
        } else {
            LocationTraceCanvas(
                traces = if (idle) lastPositions else uiState.todayTraces,
                showMapTiles = uiState.showMapTiles,
                fetchTile = fetchTile,
                interactive = false,
                modifier = mapModifier,
            )
        }
        Text(
            text = stringResource(
                when {
                    uiState.historyUnknown -> MR.string.location_dashboard_history_section
                    !idle -> MR.string.location_home_today
                    lastPositions.isEmpty() -> MR.string.location_dashboard_empty_today
                    else -> MR.string.location_home_last_positions
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

internal enum class FeatureStyle { Emergency, History, Live }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FeatureRow(
    index: Int,
    style: FeatureStyle,
    icon: ImageVector,
    title: String,
    on: Boolean,
    statusText: String,
    onClick: () -> Unit,
    warningCount: Int = 0,
    warningContentDescription: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val warning = HomebaseTheme.extendedColors.warning
    val (circle, tint) = when {
        !on -> scheme.surfaceContainerLowest to scheme.onSurfaceVariant
        style == FeatureStyle.Emergency -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        style == FeatureStyle.History -> scheme.primaryContainer to scheme.onPrimaryContainer
        else -> scheme.secondaryContainer to HomebaseTheme.extendedColors.liveSharing
    }
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val circleColor by animateColorAsState(circle, spec)
    val iconTint by animateColorAsState(tint, spec)
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = 3),
        colors = ListItemDefaults.segmentedColors(containerColor = CardDefaults.cardColors().containerColor),
        leadingContent = {
            BadgedBox(
                badge = {
                    if (warningCount > 0) {
                        Badge(
                            containerColor = warning,
                            contentColor = scheme.onSurface,
                            modifier = Modifier.semantics { warningContentDescription?.let { contentDescription = it } },
                        ) {
                            Text(stringResource(MR.string.location_tile_badge_count, warningCount))
                        }
                    }
                },
            ) {
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(circleColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
                }
            }
        },
        supportingContent = {
            Text(text = statusText, color = if (warningCount > 0) warning else scheme.onSurfaceVariant)
        },
        trailingContent = {
            Text(
                text = stringResource(if (on) MR.string.location_tile_on else MR.string.location_tile_off),
                style = MaterialTheme.typography.labelMedium,
                color = if (on) scheme.primary else scheme.onSurfaceVariant,
            )
        },
    ) {
        Text(title)
    }
}

/** The home map card grows into the History overview map and shrinks back. */
internal const val LocationMapCardKey = "location-map-card"
