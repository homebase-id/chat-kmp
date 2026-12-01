package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.ExtendedColors
import id.homebase.core.ui.theme.LocalHomebaseExtendedColors
import id.homebase.photobase.backup.BackupIndicator
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.backupPhaseOf
import id.homebase.photobase.backup.galleryIndicator
import id.homebase.resources.MR
import id.homebase.resources.photobase_indicator_attention
import id.homebase.resources.photobase_indicator_paused
import id.homebase.resources.photobase_indicator_waiting
import id.homebase.resources.photobase_indicator_up_to_date
import id.homebase.resources.photobase_indicator_working
import org.jetbrains.compose.resources.stringResource

/** Green is working or done, grey will resume by itself, amber needs the user. */
@Composable
internal fun backupIndicatorColor(indicator: BackupIndicator): Color = when (indicator) {
    BackupIndicator.Working, BackupIndicator.UpToDate -> ExtendedColors.Success
    BackupIndicator.NeedsAttention -> LocalHomebaseExtendedColors.current.warning
    BackupIndicator.Waiting, BackupIndicator.Paused -> MaterialTheme.colorScheme.onSurfaceVariant
}

internal fun backupIndicatorIcon(indicator: BackupIndicator): ImageVector = when (indicator) {
    BackupIndicator.Working -> Icons.Outlined.CloudUpload
    BackupIndicator.UpToDate -> Icons.Outlined.CloudDone
    BackupIndicator.Waiting -> Icons.Outlined.Schedule
    BackupIndicator.NeedsAttention -> Icons.Outlined.WarningAmber
    BackupIndicator.Paused -> Icons.Outlined.PauseCircleOutline
}

@Composable
fun BackupIndicatorButton(status: BackupStatus, backupEnabled: Boolean, onClick: () -> Unit) {
    val indicator = backupPhaseOf(status, backupEnabled).galleryIndicator ?: return
    val color = backupIndicatorColor(indicator)
    val icon = backupIndicatorIcon(indicator)
    val (label, tag) = when (indicator) {
        BackupIndicator.Working -> MR.string.photobase_indicator_working to "backupIndicatorWorking"
        BackupIndicator.UpToDate -> MR.string.photobase_indicator_up_to_date to "backupIndicatorUpToDate"
        BackupIndicator.Waiting -> MR.string.photobase_indicator_waiting to "backupIndicatorWaiting"
        BackupIndicator.Paused -> MR.string.photobase_indicator_paused to "backupIndicatorPaused"
        BackupIndicator.NeedsAttention -> MR.string.photobase_indicator_attention to "backupIndicatorAttention"
    }
    IconButton(onClick = onClick, modifier = Modifier.testTag("backupIndicator")) {
        when (indicator) {
            BackupIndicator.Working -> Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { status.progress },
                    modifier = Modifier.size(32.dp),
                    color = color,
                    strokeWidth = 2.dp,
                )
                Icon(
                    icon,
                    contentDescription = stringResource(label),
                    modifier = Modifier.size(18.dp).testTag(tag),
                    tint = color,
                )
            }
            else -> Icon(icon, contentDescription = stringResource(label), modifier = Modifier.testTag(tag), tint = color)
        }
    }
}
