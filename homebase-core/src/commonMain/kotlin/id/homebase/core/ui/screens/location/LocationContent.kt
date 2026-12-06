package id.homebase.core.ui.screens.location

import id.homebase.core.ui.screens.settings.NavigationBarSwitchRow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import id.homebase.core.ui.screens.settings.AppsContentMaxWidth
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import id.homebase.core.location.LocationMapProvider
import id.homebase.core.util.formatTimestamp
import id.homebase.core.widget.SettingsSectionHeader
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.ui.platform.testTag
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.location_settings_open
import id.homebase.resources.MR
import id.homebase.resources.location_history_map_disclosure
import id.homebase.resources.location_map_none
import id.homebase.resources.location_map_osm
import id.homebase.resources.location_map_section
import id.homebase.resources.location_perm_always
import id.homebase.resources.location_perm_always_hint
import id.homebase.resources.location_perm_always_settings_hint
import id.homebase.resources.location_perm_grant
import id.homebase.resources.location_perm_granted
import id.homebase.resources.location_perm_open_settings
import id.homebase.resources.location_perm_section
import id.homebase.resources.location_perm_while_in_use
import id.homebase.resources.location_settings_helper
import id.homebase.resources.location_settings_show_icon
import id.homebase.resources.location_status_last_fix
import id.homebase.resources.location_status_last_flush
import id.homebase.resources.location_status_never
import id.homebase.resources.location_status_pending
import id.homebase.resources.location_status_points_today
import id.homebase.resources.location_status_section
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource

@Composable
fun LocationContent(
    uiState: LocationUiState,
    innerPadding: PaddingValues,
    onAction: (LocationUiAction) -> Unit,
    // Set on Settings → Apps, which leads into the app.
    onOpenLocation: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(innerPadding)
            .padding(innerPadding)
            .verticalScroll(rememberScrollState())
            .wrapContentWidth()
            .widthIn(max = AppsContentMaxWidth)
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        SettingsGroup {
            onOpenLocation?.let { open ->
                SettingsRow(
                    modifier = Modifier.testTag("locationOpenButton"),
                    icon = Icons.Outlined.LocationOn,
                    title = stringResource(MR.string.location_settings_open),
                    action = SettingsRowAction.Navigate(open),
                )
            }
            NavigationBarSwitchRow(
                modifier = Modifier.testTag("locationIconToggle"),
                title = stringResource(MR.string.location_settings_show_icon),
                checked = uiState.iconVisible,
                onCheckedChange = { onAction(LocationUiAction.SetIconVisible(it)) },
                icon = Icons.Outlined.LocationOn,
            )
        }

        // On Settings → Apps, until Location is set up, its permissions wait for its own disclosure.
        if (onOpenLocation != null && !uiState.activated) return@Column


        Text(
            text = stringResource(MR.string.location_settings_helper),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ── Permissions ──
        if (uiState.trackingAvailable) {
            SettingsSectionHeader(
                title = stringResource(MR.string.location_perm_section),
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            LocationCard {
                Column {
                    PermissionRow(
                        label = stringResource(MR.string.location_perm_while_in_use),
                        granted = uiState.whileInUseGranted,
                        permanentlyDenied = uiState.whileInUsePermanentlyDenied,
                        requestEnabled = true,
                        onRequest = { onAction(LocationUiAction.RequestWhileInUseClicked) },
                        onOpenSettings = { onAction(LocationUiAction.OpenSystemSettingsClicked) },
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    PermissionRow(
                        label = stringResource(MR.string.location_perm_always),
                        granted = uiState.alwaysGranted,
                        permanentlyDenied = uiState.alwaysPermanentlyDenied,
                        // Android requires foreground location before background
                        // may even be requested; iOS escalation likewise.
                        requestEnabled = uiState.whileInUseGranted,
                        // After the first ungranted background attempt the runtime dialog won't
                        // reappear (Android 11+), so route to Settings rather than re-offer Grant.
                        forceSettings = uiState.alwaysRequestAttempted,
                        onRequest = { onAction(LocationUiAction.RequestAlwaysClicked) },
                        onOpenSettings = { onAction(LocationUiAction.OpenSystemSettingsClicked) },
                    )
                    AnimatedVisibility(
                        visible = !uiState.alwaysGranted,
                        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    ) {
                        Text(
                            // Once the runtime dialog won't reappear, guide the user to the
                            // "Allow all the time" toggle in system Settings instead.
                            text = stringResource(
                                if (uiState.alwaysRequestAttempted) {
                                    MR.string.location_perm_always_settings_hint
                                } else {
                                    MR.string.location_perm_always_hint
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                }
            }
        }

        // ── Map ──
        SettingsSectionHeader(
            title = stringResource(MR.string.location_map_section),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Column {
            LocationCard {
                Column {
                    LocationMapProvider.entries.forEachIndexed { index, provider ->
                        if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        MapOptionRow(
                            label = mapProviderLabel(provider),
                            selected = uiState.mapProvider == provider,
                            onSelect = { onAction(LocationUiAction.SetMapProvider(provider)) },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = uiState.mapProvider == LocationMapProvider.OpenStreetMap,
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                Text(
                    text = stringResource(MR.string.location_history_map_disclosure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 24.dp, end = 4.dp),
                )
            }
        }

        // ── Status ──
        SettingsSectionHeader(
            title = stringResource(MR.string.location_status_section),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        LocationCard {
            Column {
                val never = stringResource(MR.string.location_status_never)
                StatusRow(
                    label = stringResource(MR.string.location_status_last_fix),
                    value = uiState.lastFixEpochMs?.let { t ->
                        val coords = if (uiState.lastFixLat != null && uiState.lastFixLon != null) {
                            " (${uiState.lastFixLat.format5()}, ${uiState.lastFixLon.format5()})"
                        } else ""
                        formatTimestamp(Instant.fromEpochMilliseconds(t)) + coords
                    } ?: never,
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                StatusRow(
                    label = stringResource(MR.string.location_status_points_today),
                    value = uiState.pointsToday.toString(),
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                StatusRow(
                    label = stringResource(MR.string.location_status_pending),
                    value = uiState.pendingUploadCount.toString(),
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                StatusRow(
                    label = stringResource(MR.string.location_status_last_flush),
                    value = uiState.lastFlushEpochMs?.let {
                        formatTimestamp(Instant.fromEpochMilliseconds(it))
                    } ?: never,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    permanentlyDenied: Boolean,
    requestEnabled: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    forceSettings: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        when {
            granted -> Text(
                text = stringResource(MR.string.location_perm_granted),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )

            permanentlyDenied || forceSettings -> Button(onClick = onOpenSettings) {
                Text(stringResource(MR.string.location_perm_open_settings))
            }

            else -> Button(onClick = onRequest, enabled = requestEnabled) {
                Text(stringResource(MR.string.location_perm_grant))
            }
        }
    }
}

@Composable
private fun mapProviderLabel(provider: LocationMapProvider): String = when (provider) {
    LocationMapProvider.None -> stringResource(MR.string.location_map_none)
    LocationMapProvider.OpenStreetMap -> stringResource(MR.string.location_map_osm)
}

@Composable
private fun MapOptionRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

private fun Double.format5(): String {
    val scaled = kotlin.math.round(this * 1e5) / 1e5
    return scaled.toString()
}

// The colour and corners of a SettingsGroup, which the page's first card is.
@Composable
private fun LocationCard(content: @Composable ColumnScope.() -> Unit) = Card(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    content = content,
)
