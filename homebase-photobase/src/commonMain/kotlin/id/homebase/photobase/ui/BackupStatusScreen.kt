package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.common.util.formatBytes
import id.homebase.core.util.formatTimestamp
import id.homebase.core.util.formatUntilTime
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsTopBar
import id.homebase.photobase.backup.AlbumScope
import id.homebase.photobase.backup.BackupIndicator
import id.homebase.photobase.backup.BackupPhase
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.BackupWork
import id.homebase.photobase.backup.BackupWorkStage
import id.homebase.photobase.backup.HeldVideos
import id.homebase.photobase.backup.LibraryAccess
import id.homebase.photobase.backup.backupPhaseOf
import id.homebase.photobase.backup.canStartBackup
import id.homebase.resources.MR
import id.homebase.resources.moments_detail_shared_with_more
import id.homebase.resources.photobase_backup_albums
import id.homebase.resources.photobase_backup_dialog_cancel
import id.homebase.resources.photobase_backup_now
import id.homebase.resources.photobase_check_missing
import id.homebase.resources.photobase_check_missing_desc
import id.homebase.resources.photobase_check_missing_start
import id.homebase.resources.photobase_keep_open
import id.homebase.resources.photobase_status_all_backed_up
import id.homebase.resources.photobase_status_backed_up
import id.homebase.resources.photobase_status_background_refresh_caveat
import id.homebase.resources.photobase_status_failing
import id.homebase.resources.photobase_status_failures
import id.homebase.resources.photobase_status_in_progress
import id.homebase.resources.photobase_status_last_success
import id.homebase.resources.photobase_status_never
import id.homebase.resources.photobase_status_not_counted_yet
import id.homebase.resources.photobase_status_paused_auth
import id.homebase.resources.photobase_status_paused_background_refresh
import id.homebase.resources.photobase_status_paused_battery
import id.homebase.resources.photobase_status_paused_charging
import id.homebase.resources.photobase_status_paused_library
import id.homebase.resources.photobase_status_paused_locations
import id.homebase.resources.photobase_status_paused_low_power
import id.homebase.resources.photobase_status_paused_network
import id.homebase.resources.photobase_status_paused_off
import id.homebase.resources.photobase_status_paused_phone_storage
import id.homebase.resources.photobase_status_paused_sign_in
import id.homebase.resources.photobase_status_paused_storage
import id.homebase.resources.photobase_status_paused_too_hot
import id.homebase.resources.photobase_status_paused_wifi
import id.homebase.resources.photobase_status_pending
import id.homebase.resources.photobase_status_percent
import id.homebase.resources.photobase_status_preparing_photo
import id.homebase.resources.photobase_status_preparing_video
import id.homebase.resources.photobase_status_progress
import id.homebase.resources.photobase_status_retry
import id.homebase.resources.photobase_status_retry_after
import id.homebase.resources.photobase_status_retrying
import id.homebase.resources.photobase_status_running
import id.homebase.resources.photobase_status_size_backed_up
import id.homebase.resources.photobase_status_size_left
import id.homebase.resources.photobase_status_title
import id.homebase.resources.photobase_status_up_to_date
import id.homebase.resources.photobase_status_uploading_photo
import id.homebase.resources.photobase_status_uploading_video
import id.homebase.resources.photobase_status_videos_app_open
import id.homebase.resources.photobase_status_videos_wifi
import kotlin.time.Instant
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun BackupStatusScreen(
    viewModel: BackupSettingsViewModel,
    onBack: () -> Unit,
    onOpenKeepOpen: () -> Unit,
    banner: @Composable () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onAction = viewModel::onAction
    val snackbar = remember { SnackbarHostState() }
    PhotoLocationRequests(viewModel, snackbar)
    var showAlbums by remember { mutableStateOf(false) }
    var confirmCheckMissing by remember { mutableStateOf(false) }
    // Names are needed only for albums chosen by id; the camera roll says so itself.
    val albumIds = uiState.settings.albumIds
    val enabled = uiState.settings.enabled
    // Without photo access there is nothing to name, and asking could raise the system prompt.
    val chosenById = AlbumScope.of(albumIds).albumIds.isNotEmpty() && uiState.status.libraryAccess != LibraryAccess.None
    LaunchedEffect(chosenById) { if (chosenById) onAction(BackupSettingsUiAction.LoadAlbums) }
    Scaffold(
        topBar = {
            SettingsTopBar(
                title = stringResource(MR.string.photobase_status_title),
                onBack = onBack,
                actions = {
                    if (enabled) {
                        OverflowMenu { item ->
                            item(MR.string.photobase_check_missing, Icons.Outlined.CloudSync, uiState.status.canStartBackup) {
                                confirmCheckMissing = true
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            banner()
            PhotoLocationRow(uiState, onAction)
            BackupStatusContent(
                uiState.status,
                enabled,
                onRetry = { onAction(BackupSettingsUiAction.RetryFailures) },
                controls = {
                    if (enabled) BackUpNowControls(uiState.status.canStartBackup, onBackUpNow = { onAction(BackupSettingsUiAction.BackUpNow) }, onOpenKeepOpen)
                    SettingsRow(
                        icon = Icons.Outlined.PhotoAlbum,
                        title = stringResource(MR.string.photobase_backup_albums),
                        supportingText = backupAlbumsSummary(albumIds, uiState.albums, uiState.cameraCoversAllAlbums),
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
                        action = SettingsRowAction.Navigate {
                            onAction(BackupSettingsUiAction.LoadAlbums)
                            showAlbums = true
                        },
                    )
                },
            )
        }
    }
    // It queues the whole library for another look: one stray tap shouldn't start that.
    if (confirmCheckMissing) {
        AlertDialog(
            onDismissRequest = { confirmCheckMissing = false },
            title = { Text(stringResource(MR.string.photobase_check_missing)) },
            text = { Text(stringResource(MR.string.photobase_check_missing_desc)) },
            confirmButton = {
                TextButton(enabled = uiState.status.canStartBackup, onClick = {
                    confirmCheckMissing = false
                    onAction(BackupSettingsUiAction.RecheckDriveAndBackUp)
                }) { Text(stringResource(MR.string.photobase_check_missing_start)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCheckMissing = false }) { Text(stringResource(MR.string.photobase_backup_dialog_cancel)) }
            },
        )
    }
    if (showAlbums) {
        BackupAlbumsDialog(albumIds, uiState.albums, uiState.cameraCoversAllAlbums) {
            if (it != albumIds) onAction(BackupSettingsUiAction.SetAlbums(it))
            showAlbums = false
        }
    }
}

@Composable
internal fun BackUpNowControls(canStartBackup: Boolean, onBackUpNow: () -> Unit, onOpenKeepOpen: () -> Unit) {
    Button(
        onClick = onBackUpNow,
        enabled = canStartBackup,
        modifier = Modifier.fillMaxWidth().testTag("backupStatusBackUpNow"),
    ) { Text(stringResource(MR.string.photobase_backup_now)) }
    KeepOpenButton(onOpenKeepOpen)
}

@Composable
internal fun KeepOpenButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.fillMaxWidth().testTag("backupKeepOpen")) {
        Text(stringResource(MR.string.photobase_keep_open))
    }
}

@Composable
fun BackupStatusContent(
    status: BackupStatus,
    backupEnabled: Boolean,
    onRetry: () -> Unit,
    controls: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StatusHero(status, backupEnabled)
        controls()
        if (!status.nothingCountedYet) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(status.backedUpCount, stringResource(MR.string.photobase_status_backed_up), Modifier.weight(1f))
                StatTile(status.waitingCount, stringResource(MR.string.photobase_status_pending), Modifier.weight(1f))
                StatTile(status.inProgressCount, stringResource(MR.string.photobase_status_in_progress), Modifier.weight(1f))
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().testTag("backupStatusDetails"),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!status.nothingCountedYet) {
                    status.backedUpBytes?.let { DetailRow(stringResource(MR.string.photobase_status_size_backed_up), formatBytes(it)) }
                    status.remainingBytes?.let { DetailRow(stringResource(MR.string.photobase_status_size_left), formatBytes(it)) }
                }
                DetailRow(
                    stringResource(MR.string.photobase_status_last_success),
                    status.lastSuccessMs?.let { formatTimestamp(Instant.fromEpochMilliseconds(it)) }
                        ?: stringResource(MR.string.photobase_status_never),
                )
            }
        }
        if (status.failedCount > 0) FailureSection(status, onRetry)
        // Last: it comes and goes with each photo, and anything below it would jump.
        if (status.working.isNotEmpty()) WorkSection(status.working)
    }
}

@Composable
private fun StatusHero(status: BackupStatus, backupEnabled: Boolean) {
    val phase = backupPhaseOf(status, backupEnabled)
    val indicator = phase.indicator
    val color = backupIndicatorColor(indicator)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().testTag("backupStatusHero"),
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // The headline beside it says the same thing.
                Icon(backupIndicatorIcon(indicator), contentDescription = null, tint = color, modifier = Modifier.size(40.dp))
                Text(backupHeadlineOf(phase).text(), style = MaterialTheme.typography.titleLarge)
            }
            backupStatusNotes(status, phase).forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.pendingCount > 0 || status.uploadingCount > 0) {
                LinearProgressIndicator(
                    progress = { status.progress },
                    color = color,
                    modifier = Modifier.fillMaxWidth().testTag("backupStatusProgress"),
                )
                Text(
                    stringResource(MR.string.photobase_status_progress, status.backedUpCount, status.totalCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatTile(value: Long, label: String, modifier: Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = modifier) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value.toString(), style = MaterialTheme.typography.headlineSmall)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WorkSection(working: List<BackupWork>) {
    val shown = working.take(MAX_WORK_SHOWN)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().testTag("backupStatusWork"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            shown.forEach { WorkRow(it) }
            if (working.size > shown.size) {
                Text(
                    stringResource(MR.string.moments_detail_shared_with_more, working.size - shown.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun WorkRow(work: BackupWork) {
    val percent = work.percent
    val label = when (work.stage) {
        BackupWorkStage.Preparing ->
            if (work.isVideo) MR.string.photobase_status_preparing_video else MR.string.photobase_status_preparing_photo
        BackupWorkStage.Uploading ->
            if (work.isVideo) MR.string.photobase_status_uploading_video else MR.string.photobase_status_uploading_photo
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // The label beside it says photo or video.
        Icon(
            if (work.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (percent != null) {
                    Text(
                        stringResource(MR.string.photobase_status_percent, percent),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (percent == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private const val MAX_WORK_SHOWN = 3

@Composable
private fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FailureSection(status: BackupStatus, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().testTag("backupStatusFailures"),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    backupIndicatorIcon(BackupIndicator.NeedsAttention),
                    contentDescription = null,
                    tint = backupIndicatorColor(BackupIndicator.NeedsAttention),
                )
                Text(stringResource(MR.string.photobase_status_failures), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(status.failedCount.toString(), style = MaterialTheme.typography.titleMedium)
            }
            for (failure in status.failures) {
                ListItem(supportingContent = { Text(failure.deviceAssetId) }) { Text(failure.reason) }
            }
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().padding(16.dp).testTag("backupStatusRetry")) {
                Text(stringResource(MR.string.photobase_status_retry))
            }
        }
    }
}

@Composable
internal fun backupStatusSummary(status: BackupStatus, backupEnabled: Boolean): String {
    val phase = backupPhaseOf(status, backupEnabled)
    return (listOf(backupHeadlineOf(phase).text()) + backupStatusNotes(status, phase)).joinToString("\n")
}

@Composable
private fun backupStatusNotes(status: BackupStatus, phase: BackupPhase): List<String> = buildList {
    if (status.nothingCountedYet) add(stringResource(MR.string.photobase_status_not_counted_yet))
    if (showsBackgroundRefreshCaveat(status, phase)) add(stringResource(MR.string.photobase_status_background_refresh_caveat))
    if (phase is BackupPhase.Retrying) {
        add(stringResource(MR.string.photobase_status_retry_after, formatUntilTime(Instant.fromEpochMilliseconds(phase.atMs))))
    }
}

private fun showsBackgroundRefreshCaveat(status: BackupStatus, phase: BackupPhase): Boolean =
    status.backgroundRefreshOff && phase != BackupPhase.BackgroundRefreshOff && phase != BackupPhase.VideosHeld(HeldVideos.AppOpen)

internal sealed interface BackupHeadline {
    data class Plain(val resource: StringResource) : BackupHeadline

    data class Counted(val resource: PluralStringResource, val count: Long) : BackupHeadline
}

@Composable
private fun BackupHeadline.text(): String = when (this) {
    is BackupHeadline.Plain -> stringResource(resource)
    is BackupHeadline.Counted -> pluralStringResource(resource, count.toInt(), count)
}

internal fun backupHeadlineOf(phase: BackupPhase): BackupHeadline = when (phase) {
    is BackupPhase.Failing -> BackupHeadline.Counted(MR.plurals.photobase_status_failing, phase.count)
    is BackupPhase.Paused -> BackupHeadline.Plain(pauseHeadline(phase.reason))
    is BackupPhase.VideosHeld -> BackupHeadline.Plain(
        when (phase.need) {
            HeldVideos.Wifi -> MR.string.photobase_status_videos_wifi
            HeldVideos.AppOpen -> MR.string.photobase_status_videos_app_open
        },
    )
    BackupPhase.Off -> BackupHeadline.Plain(MR.string.photobase_status_paused_off)
    BackupPhase.Working -> BackupHeadline.Plain(MR.string.photobase_status_running)
    BackupPhase.UpToDate -> BackupHeadline.Plain(MR.string.photobase_status_all_backed_up)
    BackupPhase.BackgroundRefreshOff -> BackupHeadline.Plain(MR.string.photobase_status_paused_background_refresh)
    is BackupPhase.Retrying -> BackupHeadline.Plain(MR.string.photobase_status_retrying)
    BackupPhase.Waiting -> BackupHeadline.Plain(MR.string.photobase_status_up_to_date)
}

private fun pauseHeadline(reason: BackupPauseReason): StringResource = when (reason) {
    BackupPauseReason.BackupOff -> MR.string.photobase_status_paused_off
    BackupPauseReason.NoLibraryAccess -> MR.string.photobase_status_paused_library
    BackupPauseReason.SignedOut -> MR.string.photobase_status_paused_auth
    BackupPauseReason.NeedsSignIn -> MR.string.photobase_status_paused_sign_in
    BackupPauseReason.LocationsWithheld -> MR.string.photobase_status_paused_locations
    BackupPauseReason.NoNetwork -> MR.string.photobase_status_paused_network
    BackupPauseReason.WaitingForWifi -> MR.string.photobase_status_paused_wifi
    BackupPauseReason.WaitingForCharging -> MR.string.photobase_status_paused_charging
    BackupPauseReason.LowBattery -> MR.string.photobase_status_paused_battery
    BackupPauseReason.LowPowerMode -> MR.string.photobase_status_paused_low_power
    BackupPauseReason.StorageFull -> MR.string.photobase_status_paused_storage
    BackupPauseReason.PhoneStorageLow -> MR.string.photobase_status_paused_phone_storage
    BackupPauseReason.TooHot -> MR.string.photobase_status_paused_too_hot
}
