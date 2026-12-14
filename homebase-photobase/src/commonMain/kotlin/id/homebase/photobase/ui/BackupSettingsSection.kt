package id.homebase.photobase.ui

import id.homebase.core.settings.photoDescription
import id.homebase.core.settings.videoDescription
import id.homebase.resources.photobase_backup_quality_note
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.core.settings.SendQualityRows
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeviceThermostat
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.photobase.backup.AlbumScope
import id.homebase.photobase.backup.DeviceAlbum
import id.homebase.photobase.backup.LibraryAccess
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.photobase_backup_album_add
import id.homebase.resources.photobase_backup_album_add_named
import id.homebase.resources.photobase_backup_album_items
import id.homebase.resources.photobase_backup_albums_left_out
import id.homebase.resources.photobase_backup_albums_left_out_only_new
import id.homebase.resources.photobase_backup_charging_only
import id.homebase.resources.photobase_backup_keep_cool
import id.homebase.resources.photobase_backup_keep_cool_desc
import id.homebase.resources.photobase_backup_locations
import id.homebase.resources.photobase_backup_locations_desc
import id.homebase.resources.photobase_backup_quality_confirm_body
import id.homebase.resources.photobase_quality_confirm_start
import id.homebase.resources.photobase_quality_confirm_title
import id.homebase.resources.photobase_backup_enable
import id.homebase.resources.photobase_backup_enable_desc
import id.homebase.resources.photobase_backup_guidance
import id.homebase.resources.photobase_backup_newest_first
import id.homebase.resources.photobase_backup_newest_first_desc
import id.homebase.resources.photobase_backup_only_new
import id.homebase.resources.photobase_backup_only_new_desc
import id.homebase.resources.photobase_backup_status
import id.homebase.resources.photobase_backup_videos_cellular
import id.homebase.resources.photobase_backup_wifi_only
import id.homebase.resources.photobase_battery_body
import id.homebase.resources.photobase_battery_open_settings
import id.homebase.resources.photobase_battery_phone_maker
import id.homebase.resources.photobase_battery_title
import id.homebase.resources.photobase_keep_open
import id.homebase.resources.photobase_library_allow
import id.homebase.resources.photobase_library_allow_all
import id.homebase.resources.photobase_library_limited
import id.homebase.resources.photobase_library_limited_settings
import id.homebase.resources.photobase_library_none
import id.homebase.resources.settings_open_settings
import id.homebase.resources.photobase_location_allow
import id.homebase.resources.photobase_location_included
import id.homebase.resources.photobase_location_paused
import id.homebase.resources.photobase_location_withheld
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private const val PHONE_MAKER_GUIDE_URL = "https://dontkillmyapp.com/"

@Composable
fun BackupSettingsSection(
    viewModel: BackupSettingsViewModel,
    onOpenStatus: () -> Unit,
    onOpenKeepOpen: () -> Unit,
    snackbar: SnackbarHostState,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings
    val onAction = viewModel::onAction

    val onPermissionChanged = { onAction(BackupSettingsUiAction.PermissionChanged) }
    PhotoLocationRequests(viewModel, snackbar)
    // Without photo access there is nothing to count, and asking could raise the system prompt.
    val canLeaveAlbumsOut = settings.enabled && !uiState.cameraCoversAllAlbums && !AlbumScope.of(settings.albumIds).all &&
        uiState.status.libraryAccess != LibraryAccess.None
    LaunchedEffect(canLeaveAlbumsOut, uiState.status.libraryAccess) { if (canLeaveAlbumsOut) onAction(BackupSettingsUiAction.LoadAlbums) }
    uiState.confirmQuality?.let { quality ->
        ConfirmQualityDialog(
            quality = quality,
            onChoose = { onAction(BackupSettingsUiAction.ChooseQuality(it)) },
            onStart = { onAction(BackupSettingsUiAction.ConfirmQuality(quality.photo, quality.video)) },
            onCancel = { onAction(BackupSettingsUiAction.CancelQuality) },
        )
    }
    LibraryAccessRow(uiState.status.libraryAccess, uiState.status.canAskForLibrary, onPermissionChanged)
    PhotoLocationRow(uiState, onAction)
    RowGroup {
        SettingsRow(
            icon = Icons.Outlined.CloudUpload,
            title = stringResource(MR.string.photobase_backup_enable),
            supportingText = stringResource(MR.string.photobase_backup_enable_desc),
            action = SettingsRowAction.Toggle(settings.enabled) { onAction(BackupSettingsUiAction.SetEnabled(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.Info,
            title = stringResource(MR.string.photobase_backup_status),
            supportingText = backupStatusSummary(uiState.status, settings.enabled),
            action = SettingsRowAction.Navigate(onOpenStatus),
        )
    }
    if (settings.enabled) {
        TextButton(
            onClick = onOpenKeepOpen,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
        ) {
            Text(stringResource(MR.string.photobase_keep_open))
        }
    }
    val albumsLeftOut = uiState.albumsLeftOut
    if (canLeaveAlbumsOut && albumsLeftOut.isNotEmpty()) {
        AlbumsLeftOut(albumsLeftOut, onlyNew = settings.onlyNewFromMs != null, MaterialTheme.colorScheme.surfaceContainer) { onAction(BackupSettingsUiAction.AddAlbum(it)) }
    }
    RowGroup {
        SendQualityRows(
            quality = SendQuality(settings.photoQuality, settings.videoQuality),
            onChange = { q ->
                if (q.photo != settings.photoQuality) onAction(BackupSettingsUiAction.SetPhotoQuality(q.photo))
                if (q.video != settings.videoQuality) onAction(BackupSettingsUiAction.SetVideoQuality(q.video))
            },
            note = MR.string.photobase_backup_quality_note,
            videoChoices = MediaQuality.entries,
            photoDescription = { it.photoDescription },
            videoDescription = { it.videoDescription },
        )
        SettingsRow(
            icon = Icons.Outlined.Wifi,
            title = stringResource(MR.string.photobase_backup_wifi_only),
            action = SettingsRowAction.Toggle(settings.wifiOnly) { onAction(BackupSettingsUiAction.SetWifiOnly(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.Videocam,
            title = stringResource(MR.string.photobase_backup_videos_cellular),
            action = SettingsRowAction.Toggle(settings.videosOnCellular) { onAction(BackupSettingsUiAction.SetVideosOnCellular(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.BatteryChargingFull,
            title = stringResource(MR.string.photobase_backup_charging_only),
            action = SettingsRowAction.Toggle(settings.chargingOnly) { onAction(BackupSettingsUiAction.SetChargingOnly(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.DeviceThermostat,
            title = stringResource(MR.string.photobase_backup_keep_cool),
            supportingText = stringResource(MR.string.photobase_backup_keep_cool_desc),
            action = SettingsRowAction.Toggle(settings.keepPhoneCool) { onAction(BackupSettingsUiAction.SetKeepPhoneCool(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.NewReleases,
            title = stringResource(MR.string.photobase_backup_only_new),
            supportingText = stringResource(MR.string.photobase_backup_only_new_desc),
            action = SettingsRowAction.Toggle(settings.onlyNewFromMs != null) { onAction(BackupSettingsUiAction.SetOnlyNewFromNow(it)) },
        )
        SettingsRow(
            icon = Icons.Outlined.SwapVert,
            title = stringResource(MR.string.photobase_backup_newest_first),
            supportingText = stringResource(MR.string.photobase_backup_newest_first_desc),
            action = SettingsRowAction.Toggle(settings.newestFirst) { onAction(BackupSettingsUiAction.SetNewestFirst(it)) },
        )
    }
    uiState.batteryGuidance?.let { guidance ->
        ListItem(
            supportingContent = {
                Column {
                    Text(stringResource(MR.string.photobase_battery_body))
                    TextButton(onClick = guidance.openSettings) {
                        Text(stringResource(MR.string.photobase_battery_open_settings))
                    }
                    val uriHandler = LocalUriHandler.current
                    TextButton(onClick = { uriHandler.openUri(PHONE_MAKER_GUIDE_URL) }) {
                        Text(stringResource(MR.string.photobase_battery_phone_maker))
                    }
                }
            },
        ) { Text(stringResource(MR.string.photobase_battery_title)) }
    }
    Text(
        text = stringResource(MR.string.photobase_backup_guidance),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun AlbumsLeftOut(albums: List<DeviceAlbum>, onlyNew: Boolean, rowColor: Color, onAdd: (String) -> Unit) {
    // With only new photos backed up, adding a folder uploads none of what it holds now, so its count isn't promised.
    val header = if (onlyNew) {
        pluralStringResource(MR.plurals.photobase_backup_albums_left_out_only_new, albums.size, albums.size)
    } else {
        val itemCount = albums.sumOf { it.itemCount }
        val items = pluralStringResource(MR.plurals.photobase_backup_album_items, itemCount, itemCount)
        pluralStringResource(MR.plurals.photobase_backup_albums_left_out, albums.size, albums.size, items)
    }
    SettingsSectionHeader(header, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
    RowGroup {
        for (album in albums) {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = rowColor),
                supportingContent = if (onlyNew) null else {
                    { Text(pluralStringResource(MR.plurals.photobase_backup_album_items, album.itemCount, album.itemCount)) }
                },
                trailingContent = {
                    val label = stringResource(MR.string.photobase_backup_album_add_named, album.name)
                    TextButton(onClick = { onAdd(album.id) }) {
                        Text(stringResource(MR.string.photobase_backup_album_add), Modifier.clearAndSetSemantics { contentDescription = label })
                    }
                },
            ) { Text(album.name) }
        }
    }
}

@Composable
internal fun LibraryAccessRow(access: LibraryAccess, canAsk: Boolean, onChanged: () -> Unit) {
    if (access == LibraryAccess.Full) return
    val requester = rememberBackupLibraryAccess(canAsk, onChanged)
    val button = when {
        !canAsk -> MR.string.settings_open_settings
        access == LibraryAccess.None -> MR.string.photobase_library_allow
        else -> MR.string.photobase_library_allow_all
    }
    val text = when {
        access == LibraryAccess.None -> MR.string.photobase_library_none
        canAsk -> MR.string.photobase_library_limited
        else -> MR.string.photobase_library_limited_settings
    }
    ListItem(
        supportingContent = {
            Button(onClick = { requester(true) }, modifier = Modifier.testTag("libraryAccessButton")) { Text(stringResource(button)) }
        },
    ) {
        Text(stringResource(text))
    }
}

@Composable
internal fun PhotoLocationRequests(viewModel: BackupSettingsViewModel, snackbar: SnackbarHostState) {
    val onAction = viewModel::onAction
    val currentRequestPhotoLocations by rememberUpdatedState(
        rememberPhotoLocationAccess { granted -> onAction(BackupSettingsUiAction.LocationAnswered(granted)) },
    )
    LaunchedEffect(viewModel) { viewModel.photoLocationRequests.collect { tapped -> currentRequestPhotoLocations(tapped) } }
    // A grant made in system settings sends no answer.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onAction(BackupSettingsUiAction.Resumed) }
    LaunchedEffect(viewModel, snackbar) {
        viewModel.photoLocationsIncluded.collect { snackbar.showSnackbar(getString(MR.string.photobase_location_included)) }
    }
}

/** Needs [PhotoLocationRequests] on the same screen. */
@Composable
internal fun PhotoLocationRow(uiState: BackupSettingsUiState, onAction: (BackupSettingsUiAction) -> Unit) {
    if (!uiState.settings.enabled || !uiState.status.photoLocationsWithheld) return
    val include = uiState.settings.includeLocations
    Column {
        ListItem(
            modifier = Modifier.testTag("photoLocationsWithheld"),
            supportingContent = {
                Button(
                    onClick = { onAction(BackupSettingsUiAction.IncludeLocations) },
                    enabled = !uiState.locationRequestOpen,
                    modifier = Modifier.testTag("allowLocations"),
                ) {
                    Text(stringResource(MR.string.photobase_location_allow))
                }
            },
        ) { Text(stringResource(if (include) MR.string.photobase_location_paused else MR.string.photobase_location_withheld)) }
        RowGroup {
            SettingsRow(
                icon = Icons.Outlined.LocationOn,
                title = stringResource(MR.string.photobase_backup_locations),
                supportingText = stringResource(MR.string.photobase_backup_locations_desc),
                action = SettingsRowAction.Toggle(include) { onAction(BackupSettingsUiAction.SetIncludeLocations(it)) },
                modifier = Modifier.testTag("includeLocations"),
            )
        }
    }
}

@Composable
private fun ConfirmQualityDialog(
    quality: SendQuality,
    onChoose: (SendQuality) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(MR.string.photobase_quality_confirm_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(MR.string.photobase_backup_quality_confirm_body))
                QualityChoices(
                    quality = quality,
                    onPhoto = { onChoose(quality.copy(photo = it)) },
                    onVideo = { onChoose(quality.copy(video = it)) },
                    edge = 0.dp,
                    rowColor = AlertDialogDefaults.containerColor,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onStart, modifier = Modifier.testTag("confirm-start")) {
                Text(stringResource(MR.string.photobase_quality_confirm_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(MR.string.cancel)) }
        },
    )
}

@Composable
private fun RowGroup(content: @Composable ColumnScope.() -> Unit) =
    SettingsGroup(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), content = content)
