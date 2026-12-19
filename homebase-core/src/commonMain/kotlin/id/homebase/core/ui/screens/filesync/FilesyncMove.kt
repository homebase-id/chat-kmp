package id.homebase.core.ui.screens.filesync

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.NameDialog
import id.homebase.core.widget.ScrollbarLazyColumn
import id.homebase.core.widget.SegmentGap
import id.homebase.core.widget.segmentedShape
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.create
import id.homebase.resources.filesync_load_failed
import id.homebase.resources.filesync_move_here
import id.homebase.resources.filesync_move_title
import id.homebase.resources.filesync_move_title_many
import id.homebase.resources.filesync_new_folder
import id.homebase.resources.filesync_new_folder_name
import id.homebase.resources.filesync_no_folders
import id.homebase.resources.filesync_upload_here
import id.homebase.resources.filesync_upload_to_title
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Move to…: walk the folders, then move here. A folder being moved is shown but can't be opened. */
@Composable
internal fun FilesyncMoveSheet(picker: FilesyncMovePicker, onAction: (FilesyncUiAction) -> Unit) {
    var showNewFolder by remember { mutableStateOf(false) }
    if (showNewFolder) {
        NameDialog(
            title = stringResource(MR.string.filesync_new_folder),
            label = stringResource(MR.string.filesync_new_folder_name),
            confirmLabel = stringResource(MR.string.create),
            onConfirm = { name ->
                showNewFolder = false
                onAction(FilesyncUiAction.CreateFolderInPicker(name))
            },
            onDismiss = { showNewFolder = false },
        )
    }
    val uploading = picker.incoming.isNotEmpty()
    val rowColor = PickerRowColor
    AdaptiveSheet(onDismiss = { onAction(FilesyncUiAction.DismissMove) }, expandFully = true) {
        Column(modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (uploading) {
                    pluralStringResource(MR.plurals.filesync_upload_to_title, picker.incoming.size, picker.incoming.size)
                } else if (picker.nodes.size == 1) {
                    stringResource(MR.string.filesync_move_title, picker.nodes.single().name)
                } else {
                    pluralStringResource(MR.plurals.filesync_move_title_many, picker.nodes.size, picker.nodes.size)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.titleSmall) {
                Row(modifier = Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    RowIcon(Icons.Outlined.FolderOpen, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    Breadcrumbs(
                        picker.path,
                        onCrumb = { onAction(FilesyncUiAction.MovePickerToCrumb(it)) },
                        modifier = Modifier.padding(start = 4.dp, end = 8.dp),
                    )
                }
            }
            val newFolderRows = if (uploading) 1 else 0
            val segments = newFolderRows + picker.folders.size
            Column(modifier = Modifier.weight(1f, fill = false)) {
                if (uploading) {
                    val canCreate = !picker.loading && !picker.loadFailed && !picker.inDesktops
                    // The new ListItem changes the layout: needs checking on phone and desktop.
                    @Suppress("DEPRECATION")
                    ListItem(
                        headlineContent = { Text(stringResource(MR.string.filesync_new_folder)) },
                        leadingContent = {
                            RowIcon(Icons.Outlined.CreateNewFolder, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = rowColor,
                            headlineColor = MaterialTheme.colorScheme.primary,
                        ),
                        modifier = Modifier
                            .clip(segmentedShape(0, segments))
                            .alpha(if (canCreate) 1f else 0.38f)
                            .clickable(enabled = canCreate) { showNewFolder = true },
                    )
                    Spacer(Modifier.height(SegmentGap))
                }
                // Shrinks first, so a short window keeps the buttons.
                Box(modifier = Modifier.fillMaxWidth().height(320.dp).weight(1f, fill = false)) {
                    FilesyncListBody(
                        isEmpty = picker.folders.isEmpty(),
                        isLoading = picker.loading,
                        loadFailed = picker.loadFailed,
                        failedMessage = MR.string.filesync_load_failed,
                        emptyMessage = MR.string.filesync_no_folders,
                        onRetry = { onAction(FilesyncUiAction.MovePickerToCrumb(picker.path.lastIndex)) },
                    ) {
                        ScrollbarLazyColumn(Modifier.fillMaxWidth()) {
                            itemsIndexed(picker.folders, key = { _, it -> it.nodeId.toString() }) { index, folder ->
                                val moving = picker.isMoving(folder.nodeId)
                                ListItem(
                                    leadingContent = { FileTypeTile(folder, size = RowIconSize) },
                                    colors = ListItemDefaults.colors(containerColor = rowColor),
                                    modifier = Modifier
                                        .padding(top = if (index > 0) SegmentGap else 0.dp)
                                        .clip(segmentedShape(newFolderRows + index, segments))
                                        .alpha(if (moving) 0.38f else 1f)
                                        .clickable(enabled = !moving) { onAction(FilesyncUiAction.MovePickerOpen(folder)) },
                                ) { NodeName(folder, ringColor = rowColor) }
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { dismiss { onAction(FilesyncUiAction.DismissMove) } }) { Text(stringResource(MR.string.cancel)) }
                TextButton(onClick = { dismiss { onAction(FilesyncUiAction.ConfirmMove) } }, enabled = picker.canMoveHere) {
                    Text(stringResource(if (uploading) MR.string.filesync_upload_here else MR.string.filesync_move_here))
                }
            }
        }
    }
}

private val RowIconSize = 32.dp

private val PickerRowColor: Color
    @Composable get() = HomebaseTheme.extendedColors.neutralSurface.compositeOver(MaterialTheme.colorScheme.surfaceContainerHigh)

@Composable
private fun RowIcon(icon: ImageVector, container: Color, content: Color) {
    Box(modifier = Modifier.size(RowIconSize).background(container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
    }
}
