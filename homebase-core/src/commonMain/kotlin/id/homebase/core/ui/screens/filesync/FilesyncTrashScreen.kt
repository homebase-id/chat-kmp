package id.homebase.core.ui.screens.filesync

import id.homebase.core.util.StayAtTop
import id.homebase.resources.filesync_kept_within
import id.homebase.resources.filesync_special_folder_kept_in_trash
import id.homebase.resources.filesync_top_folder_kept_in_trash
import id.homebase.core.util.onSecondaryPress
import id.homebase.core.widget.HomebaseVerticalScrollbar
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.rememberLazyListState
import id.homebase.core.widget.ConfirmDialog
import id.homebase.core.widget.SelectionTopBar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.TouchPullToRefreshBox
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.common.util.formatBytes
import id.homebase.resources.MR
import id.homebase.resources.filesync_delete_forever
import id.homebase.resources.filesync_delete_forever_confirm
import id.homebase.resources.filesync_delete_forever_confirm_many
import id.homebase.resources.filesync_empty_trash
import id.homebase.resources.filesync_deleting_progress
import id.homebase.resources.filesync_deleting
import id.homebase.resources.filesync_empty_trash_confirm
import id.homebase.resources.filesync_empty_trash_confirm_count
import id.homebase.resources.filesync_file_count
import id.homebase.resources.filesync_folder_items
import id.homebase.resources.filesync_from_folder
import id.homebase.resources.filesync_more
import id.homebase.resources.filesync_restore
import id.homebase.resources.selected_count
import id.homebase.resources.filesync_trash
import id.homebase.resources.filesync_trash_empty
import id.homebase.resources.filesync_trash_failed
import id.homebase.resources.menu_back
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/** Recently deleted as a trash can: what each delete took, newest first, to restore or delete for good. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun FilesyncTrashScreen(viewModel: FilesyncTrashViewModel, places: FilesyncPlaces, onBack: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    FilesyncEventsEffect(viewModel.events, snackbarHostState, onPreviewGone = {})

    val selecting = uiState.selection.ids.isNotEmpty()
    ScreenBackHandler(enabled = selecting) { viewModel.onAction(FilesyncTrashAction.ClearSelection) }

    var askDelete by remember { mutableStateOf<Set<Uuid>?>(null) }
    var askEmpty by remember { mutableStateOf(false) }
    uiState.keptFolders?.let { kept ->
        // A top folder is never deleted from the browser, so emptying a restored one leads nowhere.
        val (top, other) = kept.partition { it.folder.isTopFolder }
        val text = listOfNotNull(
            pluralOfNames(MR.plurals.filesync_top_folder_kept_in_trash, top.map { keptInTrashName(it) }),
            pluralOfNames(MR.plurals.filesync_special_folder_kept_in_trash, other.map { keptInTrashName(it) }),
        ).joinToString("\n\n")
        KeptFoldersDialog(text) { viewModel.onAction(FilesyncTrashAction.DismissKeptFolders) }
    }
    askDelete?.let { ids ->
        val name = uiState.items.firstOrNull { it.node.nodeId in ids }?.node?.name.orEmpty()
        ConfirmDialog(
            text = if (ids.size == 1) {
                stringResource(MR.string.filesync_delete_forever_confirm, name)
            } else {
                pluralStringResource(MR.plurals.filesync_delete_forever_confirm_many, ids.size, ids.size)
            } + specialFoldersReturn(uiState.items.map { it.node }.filter { it.nodeId in ids }),
            confirmLabel = stringResource(MR.string.filesync_delete_forever),
            destructive = true,
            onConfirm = {
                askDelete = null
                viewModel.onAction(FilesyncTrashAction.DeleteForever(ids))
            },
            onDismiss = { askDelete = null },
        )
    }
    if (askEmpty) {
        ConfirmDialog(
            title = stringResource(MR.string.filesync_empty_trash),
            text = uiState.emptying.let { gone ->
                if (gone.files == 0) {
                    stringResource(MR.string.filesync_empty_trash_confirm)
                } else {
                    stringResource(
                        MR.string.filesync_empty_trash_confirm_count,
                        pluralStringResource(MR.plurals.filesync_file_count, gone.files, gone.files),
                        formatBytes(gone.bytes),
                    )
                }
            } + specialFoldersReturn(uiState.items.map { it.node }),
            confirmLabel = stringResource(MR.string.filesync_empty_trash),
            destructive = true,
            onConfirm = {
                askEmpty = false
                viewModel.onAction(FilesyncTrashAction.EmptyTrash)
            },
            onDismiss = { askEmpty = false },
        )
    }

    val title = if (selecting) {
        pluralStringResource(MR.plurals.selected_count, uiState.selection.ids.size, uiState.selection.ids.size)
    } else {
        stringResource(MR.string.filesync_trash)
    }
    val actions: @Composable RowScope.() -> Unit = {
        if (selecting) {
            RestoreButton(enabled = !uiState.busy) { viewModel.onAction(FilesyncTrashAction.Restore(uiState.selection.ids)) }
            IconButton(onClick = { askDelete = uiState.selection.ids }, enabled = !uiState.busy) {
                Icon(
                    Icons.Outlined.DeleteForever,
                    contentDescription = stringResource(MR.string.filesync_delete_forever),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            TextButton(
                onClick = { askEmpty = true },
                enabled = uiState.items.isNotEmpty() && !uiState.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(MR.string.filesync_empty_trash))
            }
        }
    }
    val body: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            val deleting = uiState.deleting
            if (deleting != null) {
                val counted = deleting.total > 0
                FilesyncProgressBar(
                    label = if (counted) stringResource(MR.string.filesync_deleting_progress, deleting.answered, deleting.total) else stringResource(MR.string.filesync_deleting),
                    fraction = (deleting.answered / deleting.total.toFloat()).takeIf { counted },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            } else if (uiState.busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            TouchPullToRefreshBox(
                isRefreshing = uiState.isLoading && uiState.items.isNotEmpty(),
                onRefresh = { viewModel.onAction(FilesyncTrashAction.Refresh) },
                modifier = Modifier.fillMaxSize(),
            ) {
                val trashList = rememberLazyListState()
                StayAtTop(trashList, firstRow = uiState.items.firstOrNull()?.node?.nodeId)
                FilesyncListBody(
                    isEmpty = uiState.items.isEmpty(),
                    isLoading = uiState.isLoading,
                    loadFailed = uiState.loadFailed,
                    failedMessage = MR.string.filesync_trash_failed,
                    emptyMessage = MR.string.filesync_trash_empty,
                    onRetry = { viewModel.onAction(FilesyncTrashAction.Refresh) },
                ) {
                    LazyColumn(state = trashList, modifier = Modifier.fillMaxSize()) {
                        items(uiState.items, key = { it.node.nodeId.toString() }) { item ->
                            TrashRow(
                                item = item,
                                folder = folderName(item.node.parentId, uiState.folderNames),
                                selected = item.node.nodeId in uiState.selection.ids,
                                enabled = !uiState.busy,
                                onToggle = { viewModel.onAction(FilesyncTrashAction.ToggleSelected(item.node.nodeId)) },
                                onRestore = { viewModel.onAction(FilesyncTrashAction.Restore(setOf(item.node.nodeId))) },
                                onDelete = { askDelete = setOf(item.node.nodeId) },
                            )
                        }
                    }
                }
                HomebaseVerticalScrollbar(Modifier.align(Alignment.CenterEnd).fillMaxHeight(), trashList)
            }
        }
    }

    FilesyncPlaceScaffold(
        place = FilesyncPlace.Trash,
        places = places,
        snackbarHostState = snackbarHostState,
        title = title,
        compactTopBar = {
            if (selecting) {
                SelectionTopBar(uiState.selection.ids.size, onClear = { viewModel.onAction(FilesyncTrashAction.ClearSelection) }, actions = actions)
            } else {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                        }
                    },
                    actions = actions,
                )
            }
        },
        actions = actions,
        content = body,
    )
}

@Composable
private fun TrashRow(
    item: FilesyncTrashItem,
    folder: String,
    selected: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val details = listOfNotNull(
        stringResource(MR.string.filesync_from_folder, folder),
        nodeDetails(item.node),
        item.count.takeIf { it > 0 }?.let { pluralStringResource(MR.plurals.filesync_folder_items, it, it) },
    ).joinToString(" · ")
    var expanded by remember { mutableStateOf(false) }
    FilesyncNodeRow(
        node = item.node,
        details = details,
        modifier = Modifier.clickable(enabled = enabled, onClick = onToggle).onSecondaryPress { if (enabled) expanded = true },
        selected = selected,
        dimDeleted = false,
        trailing = {
            Box {
                IconButton(onClick = { expanded = true }, enabled = enabled) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(MR.string.filesync_more))
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.string.filesync_restore)) },
                        leadingIcon = { Icon(Icons.Outlined.RestoreFromTrash, contentDescription = null) },
                        onClick = {
                            expanded = false
                            onRestore()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.string.filesync_delete_forever), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = {
                            expanded = false
                            onDelete()
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun keptInTrashName(kept: FilesyncKeptInTrash): String =
    kept.within?.let { stringResource(MR.string.filesync_kept_within, kept.folder.name, it.name) } ?: kept.folder.name
