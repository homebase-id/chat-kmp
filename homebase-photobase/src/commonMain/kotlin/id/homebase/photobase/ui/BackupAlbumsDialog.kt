package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import id.homebase.photobase.backup.DeviceAlbum
import id.homebase.resources.MR
import id.homebase.resources.photobase_backup_albums
import id.homebase.resources.photobase_backup_albums_default
import id.homebase.resources.photobase_backup_albums_some
import id.homebase.resources.photobase_backup_dialog_done
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Ticks are kept however the dialog closes: there is no Cancel to lose them to. */
@Composable
internal fun BackupAlbumsDialog(albumIds: Set<String>, albums: List<DeviceAlbum>, onClose: (Set<String>) -> Unit) {
    var selected by remember { mutableStateOf(albumIds) }
    AlertDialog(
        onDismissRequest = { onClose(selected) },
        title = { Text(stringResource(MR.string.photobase_backup_albums)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AlbumRow(stringResource(MR.string.photobase_backup_albums_default), checked = selected.isEmpty()) { selected = emptySet() }
                for (album in albums) {
                    val isSelected = album.id in selected
                    AlbumRow(album.name, checked = isSelected) {
                        selected = if (isSelected) selected - album.id else selected + album.id
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(selected) }) { Text(stringResource(MR.string.photobase_backup_dialog_done)) }
        },
    )
}

@Composable
private fun AlbumRow(name: String, checked: Boolean, onToggle: () -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(value = checked, role = Role.Checkbox) { onToggle() },
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
    ) { Text(name) }
}

@Composable
internal fun backupAlbumsSummary(albumIds: Set<String>, albums: List<DeviceAlbum>): String {
    if (albumIds.isEmpty()) return stringResource(MR.string.photobase_backup_albums_default)
    val names = albums.filter { it.id in albumIds }.map { it.name }
    // Names not loaded, an album gone, one unnamed or two alike, or too many to read: the count is still true.
    val readable = names.size == albumIds.size && names.size <= MAX_NAMES_SHOWN && names.none { it.isBlank() } && names.distinct().size == names.size
    return if (readable) names.joinToString(", ")
        else pluralStringResource(MR.plurals.photobase_backup_albums_some, albumIds.size, albumIds.size)
}

private const val MAX_NAMES_SHOWN = 3
