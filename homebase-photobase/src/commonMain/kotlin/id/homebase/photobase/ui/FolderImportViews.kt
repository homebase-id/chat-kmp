package id.homebase.photobase.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.ConfirmDialog
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.FolderImport
import id.homebase.photobase.backup.FolderImportOutcome
import id.homebase.photobase.backup.PhotoDropFailure
import id.homebase.resources.MR
import id.homebase.resources.photobase_bin_failed
import id.homebase.resources.photobase_drop_changed
import id.homebase.resources.photobase_drop_needs_sign_in
import id.homebase.resources.photobase_drop_no_reason
import id.homebase.resources.photobase_drop_unreadable
import id.homebase.resources.photobase_import_confirm
import id.homebase.resources.photobase_import_failed
import id.homebase.resources.photobase_import_kept
import id.homebase.resources.photobase_import_finished
import id.homebase.resources.photobase_import_not_moved
import id.homebase.resources.photobase_import_notice
import id.homebase.resources.photobase_import_stopped
import id.homebase.resources.photobase_import_title
import id.homebase.resources.photobase_import_uploading
import id.homebase.resources.storage_full_upload_failed
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import io.github.vinceglb.filekit.name
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * The gallery's "Import folder…": picks a folder, says its files will be moved and where, and starts once confirmed.
 * Carries on an unfinished import when the gallery opens. Null where folders can't be imported.
 */
@Composable
internal fun rememberFolderImport(import: FolderImport?, snackbar: SnackbarHostState): (() -> Unit)? {
    if (import == null || !import.isSupported) return null
    var asking by remember { mutableStateOf<PlatformFile?>(null) }
    val picker = rememberDirectoryPickerLauncher { picked -> asking = picked }
    LaunchedEffect(import) { import.resume() }
    val outcome = import.outcome.collectAsStateWithLifecycle().value
    LaunchedEffect(outcome) {
        if (outcome != null) {
            snackbar.show(outcome)
            import.outcomeShown(outcome)
        }
    }
    asking?.let { folder ->
        val (_, done) = import.doneFolderOf(folder) ?: return@let
        ConfirmDialog(
            title = stringResource(MR.string.photobase_import_title),
            text = stringResource(MR.string.photobase_import_notice, folder.name, done),
            confirmLabel = stringResource(MR.string.photobase_import_confirm),
            onConfirm = {
                asking = null
                import.start(folder)
            },
            onDismiss = { asking = null },
        )
    }
    return { picker.launch() }
}

@Composable
internal fun FolderImportProgressCard(import: FolderImport?, modifier: Modifier = Modifier) {
    val progress = import?.progress?.collectAsStateWithLifecycle()?.value ?: return
    PhotoDropProgressCard({ progress }, modifier)
}

private suspend fun SnackbarHostState.show(outcome: FolderImportOutcome) {
    val message = when (outcome) {
        is FolderImportOutcome.Blocked -> when (outcome.reason) {
            BackupPauseReason.NeedsSignIn -> getString(MR.string.photobase_drop_needs_sign_in)
            BackupPauseReason.StorageFull -> getString(MR.string.storage_full_upload_failed)
            else -> getString(MR.string.photobase_bin_failed)
        }
        is FolderImportOutcome.Failed -> getString(MR.string.photobase_import_stopped, outcome.reason)
        is FolderImportOutcome.Ran -> buildList {
            add(getPluralString(MR.plurals.photobase_import_finished, outcome.moved, outcome.moved, outcome.done))
            if (outcome.notMedia > 0) add(getPluralString(MR.plurals.photobase_import_kept, outcome.notMedia, outcome.notMedia))
            if (outcome.uploading > 0) add(getPluralString(MR.plurals.photobase_import_uploading, outcome.uploading, outcome.uploading))
            if (outcome.failed > 0) {
                val reason = when (val failure = outcome.failure) {
                    is PhotoDropFailure.ChangedWhileAdding -> getString(MR.string.photobase_drop_changed, failure.name)
                    is PhotoDropFailure.NotMoved -> getString(MR.string.photobase_import_not_moved, failure.name)
                    is PhotoDropFailure.Said -> failure.reason ?: getString(MR.string.photobase_drop_no_reason)
                    null -> getString(MR.string.photobase_drop_unreadable)
                }
                add(getPluralString(MR.plurals.photobase_import_failed, outcome.failed, outcome.failed, reason))
            }
        }.joinToString(" ")
    }
    showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Indefinite)
}
