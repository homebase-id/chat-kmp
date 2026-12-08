package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import id.homebase.photobase.backup.AlbumScope
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.DeviceAlbum
import id.homebase.photobase.backup.coversAll
import id.homebase.photobase.backup.showInLibrary
import id.homebase.photobase.backup.showsInLibrary
import id.homebase.photobase.backup.toggleBackupAlbum
import id.homebase.resources.MR
import id.homebase.resources.photobase_backup_albums
import id.homebase.resources.photobase_backup_album_in_library
import id.homebase.resources.photobase_backup_albums_all
import id.homebase.resources.photobase_backup_albums_folders_note
import id.homebase.resources.photobase_backup_albums_default
import id.homebase.resources.photobase_backup_albums_some
import id.homebase.resources.photobase_backup_dialog_done
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Ticks are kept however the dialog closes: there is no Cancel to lose them to. A ticked album's photos go into its own
 * phone folder unless shown in the library ([showsInLibrary]).
 */
@Composable
internal fun BackupAlbumsDialog(
    albumIds: Set<String>,
    albums: List<DeviceAlbum>,
    cameraCoversAllAlbums: Boolean,
    settings: BackupSettings,
    onClose: (albumIds: Set<String>, timelineAlbumIds: Set<String>, folderAlbumIds: Set<String>) -> Unit,
) {
    var selected by remember { mutableStateOf(albumIds) }
    var places by remember { mutableStateOf(settings) }
    val scope = AlbumScope.of(selected)
    fun toggle(id: String) = toggleBackupAlbum(selected, id, cameraCoversAllAlbums)
    AlertDialog(
        onDismissRequest = { onClose(selected, places.timelineAlbumIds, places.folderAlbumIds) },
        title = { Text(stringResource(MR.string.photobase_backup_albums)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!cameraCoversAllAlbums) {
                    AlbumRow(stringResource(MR.string.photobase_backup_albums_all), checked = scope.all) {
                        selected = toggle(AlbumScope.ALL)
                    }
                }
                // Camera alone can't be unticked: the choice is never empty.
                AlbumRow(
                    stringResource(MR.string.photobase_backup_albums_default),
                    checked = scope.all || scope.camera,
                    enabled = !scope.all && toggle(AlbumScope.CAMERA) != selected,
                ) { selected = toggle(AlbumScope.CAMERA) }
                if (albums.isNotEmpty()) {
                    Text(
                        stringResource(MR.string.photobase_backup_albums_folders_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                for (album in albums) {
                    val checked = scope.all || album.id in scope.albumIds
                    AlbumRow(
                        album.name,
                        checked = checked,
                        enabled = !scope.all,
                        shownInLibrary = places.showsInLibrary(album.id, album.name, cameraCoversAllAlbums)
                            .takeIf { checked || scope.coversAll(cameraCoversAllAlbums) },
                        onShowInLibrary = { places = places.showInLibrary(album.id, it) },
                    ) { selected = toggle(album.id) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(selected, places.timelineAlbumIds, places.folderAlbumIds) }) { Text(stringResource(MR.string.photobase_backup_dialog_done)) }
        },
    )
}

/** [shownInLibrary] null: no choice, as for Camera or an album not backed up. */
@Composable
private fun AlbumRow(
    name: String,
    checked: Boolean,
    enabled: Boolean = true,
    shownInLibrary: Boolean? = null,
    onShowInLibrary: (Boolean) -> Unit = {},
    onToggle: () -> Unit,
) {
    ListItem(
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { onToggle() },
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null, enabled = enabled) },
        supportingContent = shownInLibrary?.let { shown ->
            {
                FilterChip(
                    selected = shown,
                    onClick = { onShowInLibrary(!shown) },
                    label = { Text(stringResource(MR.string.photobase_backup_album_in_library)) },
                )
            }
        },
    ) { Text(name) }
}

@Composable
internal fun backupAlbumsSummary(albumIds: Set<String>, albums: List<DeviceAlbum>, cameraCoversAllAlbums: Boolean): String {
    val scope = AlbumScope.of(albumIds)
    if (scope.all) return stringResource(MR.string.photobase_backup_albums_all)
    if (scope.coversAll(cameraCoversAllAlbums)) return stringResource(MR.string.photobase_backup_albums_default)
    val camera = if (scope.camera) listOf(stringResource(MR.string.photobase_backup_albums_default)) else emptyList()
    val chosen = scope.albumIds
    val names = albums.filter { it.id in chosen }.map { it.name }
    // Names not loaded, an album gone, one unnamed or two alike, or too many to read: the count is still true.
    val readable = names.size == chosen.size && names.size <= MAX_NAMES_SHOWN && names.none { it.isBlank() } && names.distinct().size == names.size
    val albumsPart = if (readable) names else listOf(pluralStringResource(MR.plurals.photobase_backup_albums_some, chosen.size, chosen.size))
    return (camera + albumsPart).joinToString(", ")
}

private const val MAX_NAMES_SHOWN = 3
