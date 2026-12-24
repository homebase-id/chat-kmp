package id.homebase.core.ui.screens.location.livelocation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.unit.dp
import id.homebase.core.location.map.rememberMapCameraState
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.resources.cancel
import id.homebase.resources.live_location_recenter
import id.homebase.resources.live_location_sharing_with
import id.homebase.resources.live_location_updated
import id.homebase.resources.live_location_you
import id.homebase.resources.location_dashboard_stop_confirm_body
import id.homebase.resources.location_dashboard_stop_confirm_title
import id.homebase.resources.stop_sharing
import id.homebase.resources.time_ago_just_now
import id.homebase.resources.time_minutes_ago
import org.jetbrains.compose.resources.pluralStringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.core.ui.screens.location.MapEmptyState
import id.homebase.core.ui.screens.location.MapsOffState
import id.homebase.core.permissions.PermissionStatus
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.createPermissionsManager
import id.homebase.core.permissions.isLocationPermissionGranted
import id.homebase.resources.MR
import id.homebase.resources.live_location_empty
import id.homebase.resources.live_location_enable_gps_confirm
import id.homebase.resources.live_location_enable_gps_dismiss
import id.homebase.resources.live_location_enable_gps_text
import id.homebase.resources.live_location_enable_gps_title
import id.homebase.resources.live_location_title
import id.homebase.resources.menu_back
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveLocationScreen(
    viewModel: LiveLocationViewModel,
    onNavigateBack: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val previewProvider = koinInject<LocationPreviewProvider>()

    // Your own dot needs location permission (the map's transient GPS hold arms the tracker only when
    // permitted — history is irrelevant). On each open, if permission is missing, prompt for it; on
    // grant, re-arm GPS so the dot appears without leaving the map or enabling history (#841).
    var permanentlyDenied by remember { mutableStateOf(false) }
    var showEnableGpsDialog by remember { mutableStateOf(false) }
    val permissionsManager = createPermissionsManager { type, status, deniedForever ->
        if (type != PermissionType.LOCATION) return@createPermissionsManager
        if (status == PermissionStatus.GRANTED) {
            showEnableGpsDialog = false
            viewModel.onPermissionGranted()
        } else {
            permanentlyDenied = deniedForever
        }
    }

    // Prompt on entry when un-permitted. Plain remember (not saveable) so a fresh open re-prompts.
    LaunchedEffect(Unit) {
        if (!isLocationPermissionGranted()) showEnableGpsDialog = true
    }
    // Returning from system Settings: if permission was granted there, clear the prompt and arm GPS.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && isLocationPermissionGranted()) {
                showEnableGpsDialog = false
                viewModel.onPermissionGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showEnableGpsDialog) {
        AlertDialog(
            onDismissRequest = { showEnableGpsDialog = false },
            title = { Text(stringResource(MR.string.live_location_enable_gps_title)) },
            text = { Text(stringResource(MR.string.live_location_enable_gps_text)) },
            confirmButton = {
                TextButton(onClick = {
                    // Once permanently denied, the OS won't re-prompt — send the user to Settings.
                    if (permanentlyDenied) permissionsManager.launchSettings()
                    else permissionsManager.askPermission(PermissionType.LOCATION)
                }) { Text(stringResource(MR.string.live_location_enable_gps_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showEnableGpsDialog = false }) {
                    Text(stringResource(MR.string.live_location_enable_gps_dismiss))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.live_location_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
        ) {
            AnimatedContent(
                targetState = uiState.showMapTiles,
                transitionSpec = {
                    fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec)
                },
                label = "liveLocationBody",
            ) { showMapTiles ->
                if (!showMapTiles) {
                    // Maps off → a tile-less canvas is just blank; show a tappable "turn on maps"
                    // state instead (#811).
                    Box(modifier = Modifier.fillMaxSize()) {
                        MapsOffState(
                            onOpenSetup = onOpenSetup,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        val camera = rememberMapCameraState()
                        var recenterKey by remember { mutableIntStateOf(0) }
                        var selectedKey by remember { mutableStateOf<String?>(null) }
                        LiveLocationMap(
                            markers = uiState.markers,
                            showMapTiles = true,
                            fetchTile = { z, x, y -> previewProvider.getTilePng(z, x, y) },
                            emptyCenter = uiState.emptyCenter,
                            cameraState = camera,
                            recenterKey = recenterKey,
                            onMarkerClick = { selectedKey = it.key.takeIf { key -> key != selectedKey } },
                        )
                        AnimatedVisibility(
                            visible = camera.isUserPositioned && uiState.markers.isNotEmpty(),
                            enter = fadeIn(fadeSpec),
                            exit = fadeOut(fadeSpec),
                            modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
                        ) {
                            SmallFloatingActionButton(
                                onClick = { recenterKey++ },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Icon(Icons.Filled.CenterFocusStrong, contentDescription = stringResource(MR.string.live_location_recenter))
                            }
                        }
                        LiveInfoCard(
                            selected = uiState.markers.firstOrNull { it.key == selectedKey },
                            sharingWithCount = uiState.sharingWithCount,
                            onStop = viewModel::stopSharing,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                        AnimatedVisibility(
                            visible = uiState.markers.isEmpty() && uiState.sharingWithCount == 0,
                            enter = fadeIn(fadeSpec),
                            exit = fadeOut(fadeSpec),
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                MapEmptyState(onMap = uiState.emptyCenter != null) {
                                    Text(
                                        text = stringResource(MR.string.live_location_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveInfoCard(
    selected: LiveMarker?,
    sharingWithCount: Int,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmStop by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = selected != null || sharingWithCount > 0,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
        modifier = modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (selected != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiveLocationMarker(selected.copy(ageMs = 0, isSelf = false))
                        Column {
                            Text(
                                text = (if (selected.isSelf) stringResource(MR.string.live_location_you) else selected.name).withEmojiFont(),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val minutes = (selected.ageMs / 60_000L).toInt()
                            Text(
                                text = stringResource(
                                    MR.string.live_location_updated,
                                    if (minutes < 1) stringResource(MR.string.time_ago_just_now)
                                    else stringResource(MR.string.time_minutes_ago, minutes.toString()),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (sharingWithCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = pluralStringResource(MR.plurals.live_location_sharing_with, sharingWithCount, sharingWithCount),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { confirmStop = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(stringResource(MR.string.stop_sharing))
                        }
                    }
                }
            }
        }
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(MR.string.location_dashboard_stop_confirm_title)) },
            text = { Text(stringResource(MR.string.location_dashboard_stop_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    onStop()
                }) { Text(stringResource(MR.string.stop_sharing)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text(stringResource(MR.string.cancel)) }
            },
        )
    }
}
