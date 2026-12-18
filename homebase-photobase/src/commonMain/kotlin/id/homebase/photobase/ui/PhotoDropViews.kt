package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.common.widget.FileDropWording
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.PhotoDropFailure
import id.homebase.photobase.backup.PhotoDropOutcome
import id.homebase.photobase.backup.PhotoDropProgress
import id.homebase.resources.MR
import id.homebase.resources.photobase_bin_failed
import id.homebase.resources.photobase_drop_added
import id.homebase.resources.photobase_drop_changed
import id.homebase.resources.photobase_drop_no_reason
import id.homebase.resources.photobase_drop_retrying
import id.homebase.resources.photobase_drop_already_there
import id.homebase.resources.photobase_drop_deleted_before
import id.homebase.resources.photobase_drop_failed
import id.homebase.resources.photobase_drop_folders_subtitle
import id.homebase.resources.photobase_drop_hint
import id.homebase.resources.photobase_drop_needs_sign_in
import id.homebase.resources.photobase_drop_not_media
import id.homebase.resources.photobase_drop_nothing
import id.homebase.resources.photobase_drop_reading
import id.homebase.resources.photobase_drop_rejected_title
import id.homebase.resources.photobase_drop_sending
import id.homebase.resources.photobase_drop_stopped
import id.homebase.resources.photobase_drop_title
import id.homebase.resources.photobase_drop_unreadable
import id.homebase.resources.photobase_import_not_moved
import id.homebase.resources.storage_full_upload_failed
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal val PhotoDropWording = FileDropWording(
    MR.string.photobase_drop_title,
    MR.string.photobase_drop_hint,
    MR.string.photobase_drop_rejected_title,
    MR.string.photobase_drop_folders_subtitle,
)

@Composable
internal fun PhotoDropProgressCard(progressNow: () -> PhotoDropProgress?, modifier: Modifier = Modifier) {
    val progress = progressNow() ?: return
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            val total = progress.total
            Text(
                text = if (total == null) {
                    stringResource(MR.string.photobase_drop_reading)
                } else {
                    pluralStringResource(MR.plurals.photobase_drop_sending, total, minOf(progress.done + 1, total), total)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

internal suspend fun SnackbarHostState.show(outcome: PhotoDropOutcome) {
    val message = when (outcome) {
        is PhotoDropOutcome.Blocked -> when (outcome.reason) {
            BackupPauseReason.NeedsSignIn -> getString(MR.string.photobase_drop_needs_sign_in)
            BackupPauseReason.StorageFull -> getString(MR.string.storage_full_upload_failed)
            else -> getString(MR.string.photobase_bin_failed)
        }
        is PhotoDropOutcome.Failed -> getString(MR.string.photobase_drop_stopped, outcome.reason)
        is PhotoDropOutcome.Done -> buildList {
            suspend fun count(resource: PluralStringResource, n: Int) {
                if (n > 0) add(getPluralString(resource, n, n))
            }
            count(MR.plurals.photobase_drop_added, outcome.added)
            count(MR.plurals.photobase_drop_already_there, outcome.alreadyThere)
            count(MR.plurals.photobase_drop_deleted_before, outcome.deletedBefore)
            count(MR.plurals.photobase_drop_retrying, outcome.retrying)
            count(MR.plurals.photobase_drop_not_media, outcome.notMedia)
            if (outcome.failed > 0) {
                val reason = when (val failure = outcome.failure) {
                    is PhotoDropFailure.ChangedWhileAdding -> getString(MR.string.photobase_drop_changed, failure.name)
                    is PhotoDropFailure.NotMoved -> getString(MR.string.photobase_import_not_moved, failure.name)
                    is PhotoDropFailure.Said -> failure.reason ?: getString(MR.string.photobase_drop_no_reason)
                    null -> getString(MR.string.photobase_drop_unreadable)
                }
                add(getPluralString(MR.plurals.photobase_drop_failed, outcome.failed, outcome.failed, reason))
            }
        }.joinToString(" ").ifEmpty { getString(MR.string.photobase_drop_nothing) }
    }
    showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
}
