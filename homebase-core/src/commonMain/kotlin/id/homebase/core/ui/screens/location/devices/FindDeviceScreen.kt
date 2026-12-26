package id.homebase.core.ui.screens.location.devices

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import id.homebase.api.sync.FirstSync
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.resources.location_device_no_fix
import id.homebase.resources.location_device_this_device
import id.homebase.core.util.formatTimeAgo
import id.homebase.resources.location_label
import kotlin.time.Instant
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.core.ui.screens.location.LastSeenRow
import id.homebase.core.ui.screens.location.history.LocationTraceCanvas
import id.homebase.resources.MR
import id.homebase.resources.location_device_unnamed
import id.homebase.resources.location_find_freshness
import id.homebase.resources.location_find_no_location
import id.homebase.resources.location_find_refresh
import id.homebase.resources.location_find_title
import id.homebase.resources.menu_back
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * Find device: with no [FindDeviceUiState.deviceId] this is the device picker;
 * with one it shows the device's last known position (today's trail, last
 * point emphasized) and an honest freshness note — the position is only as
 * current as the device's last upload plus this device's last sync.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FindDeviceScreen(
    viewModel: FindDeviceViewModel,
    onNavigateBack: () -> Unit,
    onOpenDevice: (Uuid) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val previewProvider = koinInject<LocationPreviewProvider>()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        uiState.device?.let { d ->
                            d.name ?: stringResource(MR.string.location_device_unnamed, d.shortId)
                        } ?: stringResource(MR.string.location_find_title)
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back),
                        )
                    }
                },
                actions = {
                    if (uiState.deviceId != null) {
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(MR.string.location_find_refresh),
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        if (uiState.deviceId == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
                    .padding(innerPadding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                uiState.devices.forEachIndexed { index, device ->
                    FindDeviceRow(device, index, uiState.devices.size) { onOpenDevice(device.deviceId) }
                }
                if (uiState.devices.isEmpty() && uiState.firstSync is FirstSync.Failed) {
                    FirstSyncScreen(uiState.firstSync, MR.string.location_label, viewModel::syncAgain)
                } else if ((uiState.isLoading || uiState.firstSync == FirstSync.Running) && uiState.devices.isEmpty()) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(32.dp),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
                    .padding(innerPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The card sits under the map, not over it: the fit could otherwise put the last-seen pin under it.
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val trace = uiState.deviceTrace
                    when {
                        trace == null && uiState.firstSync is FirstSync.Failed ->
                            FirstSyncScreen(uiState.firstSync, MR.string.location_label, viewModel::syncAgain)

                        (uiState.isLoading || uiState.firstSync == FirstSync.Running) && trace == null ->
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))

                        trace == null ->
                            Text(
                                text = stringResource(MR.string.location_find_no_location),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            )

                        else ->
                            LocationTraceCanvas(
                                traces = listOf(trace),
                                showMapTiles = uiState.showMapTiles,
                                fetchTile = { z, x, y -> previewProvider.getTilePng(z, x, y) },
                                highlightLast = true,
                                modifier = Modifier.fillMaxSize().clipToBounds(),
                            )
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 3.dp,
                    modifier = Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
                ) {
                    Column(Modifier.padding(vertical = 8.dp)) {
                        val lastFix = uiState.device?.lastFix
                        val motion = MaterialTheme.motionScheme
                        AnimatedVisibility(
                            visible = lastFix != null,
                            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                        ) {
                            if (lastFix != null) LastSeenRow(lastFix)
                        }
                        Text(
                            text = stringResource(MR.string.location_find_freshness),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FindDeviceRow(device: LocationDeviceInfo, index: Int, count: Int, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        leadingContent = {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(deviceIcon(device.platform), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        },
        supportingContent = {
            Text(
                device.lastFix?.let { formatTimeAgo(Instant.fromEpochMilliseconds(it.t)) }
                    ?: stringResource(MR.string.location_device_no_fix),
            )
        },
        trailingContent = if (device.isThisDevice) {
            {
                Text(
                    text = stringResource(MR.string.location_device_this_device),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
    ) {
        Text(device.name ?: stringResource(MR.string.location_device_unnamed, device.shortId))
    }
}
