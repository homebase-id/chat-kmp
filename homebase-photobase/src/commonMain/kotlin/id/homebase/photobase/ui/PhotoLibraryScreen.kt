package id.homebase.photobase.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.core.widget.SettingsTopBar
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.resources.MR
import id.homebase.resources.photobase_album_new
import id.homebase.resources.photobase_albums_none
import id.homebase.resources.photobase_albums_title
import id.homebase.resources.photobase_album_failed
import id.homebase.resources.photobase_label
import id.homebase.resources.photobase_library_count
import id.homebase.resources.photobase_moments_chats
import id.homebase.resources.photobase_moments_title
import id.homebase.resources.photobase_phone_folders_title
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** One album per chat whose moments were copied into Photos. */
@Composable
fun MomentAlbumsScreen(viewModel: PhotoLibraryViewModel, onOpen: (PhotoGallery) -> Unit, onBack: () -> Unit) {
    val albums by viewModel.momentAlbums.collectAsStateWithLifecycle()
    Scaffold(topBar = { SettingsTopBar(stringResource(MR.string.photobase_moments_title), onBack) }) { innerPadding ->
        LazyVerticalGrid(columns = GridCells.Adaptive(160.dp), modifier = Modifier.padding(innerPadding)) {
            items(albums.orEmpty(), key = { it.id.toString() }) { album ->
                AlbumCard(album.name, album.cover, photosCounted(album.photos), onOpen = { onOpen(PhotoGallery.MomentsAlbum(album.id)) }, modifier = Modifier.padding(8.dp))
            }
        }
    }
}

@Composable
fun PhotoLibraryScreen(viewModel: PhotoLibraryViewModel, onOpen: (PhotoGallery) -> Unit, onOpenMoments: () -> Unit, onBack: () -> Unit) {
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val phoneFolders by viewModel.phoneFolders.collectAsStateWithLifecycle()
    val momentAlbums by viewModel.momentAlbums.collectAsStateWithLifecycle()
    val firstSync by viewModel.firstSync.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.createFailed.collect { snackbar.showSnackbar(getString(MR.string.photobase_album_failed)) } }
    if (naming) {
        NewAlbumDialog(
            onCreate = { naming = false; viewModel.createAlbum(it) },
            onDismiss = { naming = false },
        )
    }
    Scaffold(
        topBar = { SettingsTopBar(stringResource(MR.string.photobase_albums_title), onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innerPadding ->
        LazyVerticalGrid(columns = GridCells.Adaptive(160.dp), modifier = Modifier.padding(innerPadding)) {
            items(counts.toList(), key = { it.first.key }, span = { GridItemSpan(maxLineSpan) }) { (gallery, count) ->
                SettingsRow(
                    icon = gallery.look.icon,
                    title = stringResource(gallery.look.title),
                    supportingText = count?.let { pluralStringResource(MR.plurals.photobase_library_count, it, it) },
                    action = SettingsRowAction.Navigate { onOpen(gallery) },
                )
            }
            item(key = "albums", span = { GridItemSpan(maxLineSpan) }) {
                SettingsSectionHeader(stringResource(MR.string.photobase_albums_title), Modifier.padding(start = 16.dp, top = 16.dp)) {
                    IconButton(onClick = { naming = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = stringResource(MR.string.photobase_album_new))
                    }
                }
            }
            momentAlbums?.takeIf { it.isNotEmpty() }?.let { chats ->
                item(key = "moments") {
                    AlbumCard(
                        name = stringResource(MR.string.photobase_moments_title),
                        cover = chats.mapNotNull { it.cover }.maxByOrNull { it.capturedAtMs },
                        counted = pluralStringResource(MR.plurals.photobase_moments_chats, chats.size, chats.size),
                        onOpen = onOpenMoments,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            if (firstSync.unfinished && albums.isNullOrEmpty() && momentAlbums.isNullOrEmpty()) {
                item(key = "loading", span = { GridItemSpan(maxLineSpan) }) { FirstSyncScreen(firstSync, MR.string.photobase_label, viewModel.syncAgain) }
            } else if (albums?.isEmpty() == true && momentAlbums.isNullOrEmpty()) {
                item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(MR.string.photobase_albums_none),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            items(albums.orEmpty(), key = { it.id.toString() }) { album ->
                AlbumCard(album.name, album.cover, photosCounted(album.photos), onOpen = { onOpen(PhotoGallery.Album(album.id)) }, modifier = Modifier.padding(8.dp))
            }
            if (!phoneFolders.isNullOrEmpty()) {
                item(key = "phone", span = { GridItemSpan(maxLineSpan) }) {
                    SettingsSectionHeader(stringResource(MR.string.photobase_phone_folders_title), Modifier.padding(start = 16.dp, top = 16.dp))
                }
                item(key = "phone-row", span = { GridItemSpan(maxLineSpan) }) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                        items(phoneFolders.orEmpty(), key = { PhotoGallery.PhoneFolder(it.id).key }) { folder ->
                            val name = folder.name.ifBlank { stringResource(MR.string.photobase_phone_folders_title) }
                            AlbumCard(name, folder.cover, photosCounted(folder.photos), onOpen = { onOpen(PhotoGallery.PhoneFolder(folder.id)) }, modifier = Modifier.width(144.dp))
                        }
                    }
                }
            }
        }
    }
}
