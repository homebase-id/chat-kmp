package id.homebase.photobase.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.ConfirmDialog
import id.homebase.photobase.backup.FolderImport
import id.homebase.photobase.backup.FolderImportOutcome
import id.homebase.photobase.backup.ImportCheck
import id.homebase.resources.MR
import id.homebase.resources.ok
import id.homebase.resources.photobase_import_another_unfinished
import id.homebase.resources.photobase_import_cant_title
import id.homebase.resources.photobase_import_confirm
import id.homebase.resources.photobase_import_failed
import id.homebase.resources.photobase_import_kept
import id.homebase.resources.photobase_import_finished
import id.homebase.resources.photobase_import_folder_missing
import id.homebase.resources.photobase_import_notice
import id.homebase.resources.photobase_import_stopped
import id.homebase.resources.photobase_import_sync_folder
import id.homebase.resources.photobase_import_title
import id.homebase.resources.photobase_import_uploading
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import io.github.vinceglb.filekit.name
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal class ImportFolderAction(val enabled: Boolean, val start: () -> Unit)

/**
 * The gallery's "Import folder…": picks a folder, says its files will be moved and where, and starts once confirmed.
 * Carries on an unfinished import when the gallery opens. Null where folders can't be imported.
 */
@Composable
internal fun rememberFolderImport(import: FolderImport?, snackbar: SnackbarHostState): ImportFolderAction? {
    if (import == null || !import.isSupported) return null
    var asking by remember { mutableStateOf<Pair<PlatformFile, ImportCheck>?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberDirectoryPickerLauncher { picked ->
        if (picked != null) scope.launch { import.check(picked)?.let { asking = picked to it } }
    }
    LaunchedEffect(import) { import.resume() }
    val progress = import.progress.collectAsStateWithLifecycle()
    val going by remember(progress) { derivedStateOf { progress.value != null } }
    val outcome = import.outcome.collectAsStateWithLifecycle().value
    LaunchedEffect(outcome) {
        if (outcome != null) {
            snackbar.show(outcome)
            import.outcomeShown(outcome)
        }
    }
    asking?.let { (folder, check) ->
        when (check) {
            is ImportCheck.Ready -> ConfirmDialog(
                title = stringResource(MR.string.photobase_import_title),
                text = stringResource(MR.string.photobase_import_notice, folder.name, check.done),
                confirmLabel = stringResource(MR.string.photobase_import_confirm),
                onConfirm = {
                    asking = null
                    import.start(folder)
                },
                onDismiss = { asking = null },
            )
            is ImportCheck.SyncServiceFolder -> CantImportDialog(
                stringResource(MR.string.photobase_import_sync_folder, check.service),
            ) { asking = null }
            is ImportCheck.AnotherUnfinished -> CantImportDialog(
                stringResource(MR.string.photobase_import_another_unfinished, check.root),
            ) { asking = null }
        }
    }
    return ImportFolderAction(enabled = !going) { picker.launch() }
}

@Composable
private fun CantImportDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.string.photobase_import_cant_title)) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.ok)) } },
    )
}

@Composable
internal fun FolderImportProgressCard(import: FolderImport?, modifier: Modifier = Modifier) {
    val progress = import?.progress?.collectAsStateWithLifecycle()?.value ?: return
    PhotoDropProgressCard({ progress }, modifier)
}

private suspend fun SnackbarHostState.show(outcome: FolderImportOutcome) {
    val message = when (outcome) {
        is FolderImportOutcome.Blocked -> blockedMessage(outcome.reason)
        is FolderImportOutcome.FolderMissing -> getString(MR.string.photobase_import_folder_missing, outcome.root)
        is FolderImportOutcome.Failed -> getString(MR.string.photobase_import_stopped, outcome.reason)
        is FolderImportOutcome.Ran -> buildList {
            add(getPluralString(MR.plurals.photobase_import_finished, outcome.moved, outcome.moved, outcome.done))
            if (outcome.notMedia > 0) add(getPluralString(MR.plurals.photobase_import_kept, outcome.notMedia, outcome.notMedia))
            if (outcome.uploading > 0) add(getPluralString(MR.plurals.photobase_import_uploading, outcome.uploading, outcome.uploading))
            if (outcome.failed > 0) add(getPluralString(MR.plurals.photobase_import_failed, outcome.failed, outcome.failed, reasonOf(outcome.failure)))
        }.joinToString(" ")
    }
    showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Indefinite)
}
