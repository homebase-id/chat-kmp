package id.homebase.photobase.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.HeartBroken
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.MoveUp
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import id.homebase.api.client.FailureKind
import id.homebase.core.widget.WithTooltip
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.PhotoShelf
import id.homebase.resources.MR
import id.homebase.resources.action_undo
import id.homebase.resources.error_unknown
import id.homebase.resources.photobase_add_to_library
import id.homebase.resources.photobase_album_add
import id.homebase.resources.photobase_album_failed
import id.homebase.resources.photobase_comments_delete_failed
import id.homebase.resources.photobase_comments_failed
import id.homebase.resources.photobase_album_added
import id.homebase.resources.photobase_album_remove
import id.homebase.resources.photobase_album_removed
import id.homebase.resources.photobase_archive_archived
import id.homebase.resources.photobase_favorites_add
import id.homebase.resources.photobase_favorites_added
import id.homebase.resources.photobase_favorites_remove
import id.homebase.resources.photobase_favorites_removed
import id.homebase.resources.photobase_archive_move
import id.homebase.resources.photobase_archive_unarchive
import id.homebase.resources.photobase_archive_unarchived
import id.homebase.resources.photobase_bin_changed_elsewhere
import id.homebase.resources.photobase_bin_delete_forever
import id.homebase.resources.photobase_bin_deleted
import id.homebase.resources.photobase_bin_failed
import id.homebase.resources.photobase_bin_move
import id.homebase.resources.photobase_bin_moved
import id.homebase.resources.photobase_bin_refused
import id.homebase.resources.photobase_bin_restore
import id.homebase.resources.photobase_bin_restored
import id.homebase.resources.photobase_library_added
import id.homebase.resources.photobase_library_taken_out
import id.homebase.resources.photobase_phone_folder_moved_back
import id.homebase.resources.photobase_phone_folder_moved_to_timeline
import id.homebase.resources.photobase_phone_folder_to_timeline
import id.homebase.resources.file_save_failed
import id.homebase.resources.file_saved_to
import id.homebase.resources.photobase_save_missing
import id.homebase.resources.photobase_save_no_access
import id.homebase.resources.photobase_save_not_converted
import id.homebase.resources.photobase_save_sign_in
import id.homebase.resources.photobase_share_busy
import id.homebase.resources.photobase_share_as_moment
import id.homebase.resources.photobase_moment_shared
import id.homebase.resources.photobase_moment_share_failed
import id.homebase.resources.you
import id.homebase.chat.widget.label
import id.homebase.resources.photobase_share_failed
import id.homebase.resources.photobase_share_keeps_metadata
import id.homebase.resources.photobase_share_missing
import id.homebase.resources.photobase_share_no_access
import id.homebase.resources.photobase_share_only_original
import id.homebase.resources.photobase_share_sign_in
import id.homebase.resources.photobase_share_unreachable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SelectionToolbar(
    gallery: PhotoGallery,
    enabled: Boolean,
    picked: PickedPhotos,
    onAction: (PhotoGalleryUiAction) -> Unit,
    onConfirm: (PhotoGalleryUiAction) -> Unit,
    onAddToAlbum: () -> Unit,
    modifier: Modifier = Modifier,
    /** Null when Share as moment isn't offered. */
    onShareAsMoment: (() -> Unit)? = null,
) {
    HorizontalFloatingToolbar(expanded = true, modifier = modifier) {
        val moveTo = { to: PhotoShelf -> { onAction(PhotoGalleryUiAction.MoveSelected(to)) } }
        val heart: @Composable () -> Unit = { FavoriteButton(picked.favorites, enabled) { onAction(PhotoGalleryUiAction.SetFavorite(!picked.favorites)) } }
        val toAlbum: @Composable () -> Unit = { AlbumButton(enabled, onAddToAlbum) }
        val toLibrary: @Composable () -> Unit = { ToolbarAction(Icons.Outlined.MoveUp, MR.string.photobase_add_to_library, enabled) { onAction(PhotoGalleryUiAction.ToTimeline()) } }
        val toBin: @Composable () -> Unit = { ToolbarAction(Icons.Outlined.Delete, MR.string.photobase_bin_move, enabled) { onConfirm(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Bin)) } }
        val asMoment: @Composable (OverflowMenuItem) -> Unit = { item ->
            if (onShareAsMoment != null) item(MR.string.photobase_share_as_moment, Icons.Outlined.AutoAwesome, enabled && picked.held, onShareAsMoment)
        }
        when (gallery.shelf) {
            PhotoShelf.Library -> {
                heart()
                toAlbum()
                // Four fit: a phone folder's photos and the apps' copies go to the timeline rather than to the archive.
                if (gallery is PhotoGallery.PhoneFolder) {
                    ToolbarAction(Icons.Outlined.MoveUp, MR.string.photobase_phone_folder_to_timeline, enabled) { onAction(PhotoGalleryUiAction.ToTimeline()) }
                } else if (gallery == PhotoGallery.FromApps) {
                    toLibrary()
                } else {
                    ToolbarAction(Icons.Outlined.Archive, MR.string.photobase_archive_move, enabled, moveTo(PhotoShelf.Archive))
                }
                toBin()
                if (onShareAsMoment != null) OverflowMenu(asMoment)
            }
            PhotoShelf.Archive -> {
                heart()
                toAlbum()
                ToolbarAction(Icons.Outlined.Unarchive, MR.string.photobase_archive_unarchive, enabled, moveTo(PhotoShelf.Library))
                toBin()
                if (onShareAsMoment != null) OverflowMenu(asMoment)
            }
            PhotoShelf.Bin -> {
                ToolbarAction(Icons.Outlined.RestoreFromTrash, MR.string.photobase_bin_restore, enabled, moveTo(PhotoShelf.Library))
                ToolbarAction(Icons.Outlined.DeleteForever, MR.string.photobase_bin_delete_forever, enabled) { onConfirm(PhotoGalleryUiAction.DeleteForGood) }
            }
            null -> if (gallery is PhotoGallery.Tagged) {
                if (gallery == PhotoGallery.Favorites) {
                    ToolbarAction(Icons.Outlined.HeartBroken, MR.string.photobase_favorites_remove, enabled) { onAction(PhotoGalleryUiAction.SetFavorite(false)) }
                } else {
                    heart()
                }
                toAlbum()
                if (picked.addableToLibrary) toLibrary()
                toBin()
                OverflowMenu { item ->
                    if (picked.archived) {
                        item(MR.string.photobase_archive_unarchive, Icons.Outlined.Unarchive, enabled, moveTo(PhotoShelf.Library))
                    } else {
                        item(MR.string.photobase_archive_move, Icons.Outlined.Archive, enabled, moveTo(PhotoShelf.Archive))
                    }
                    if (gallery is PhotoGallery.Album) {
                        item(MR.string.photobase_album_remove, Icons.Outlined.RemoveCircleOutline, enabled) { onAction(PhotoGalleryUiAction.RemoveSelectedFromAlbum) }
                    }
                    asMoment(item)
                }
            }
        }
    }
}

@Composable
internal fun FavoriteButton(favorite: Boolean, enabled: Boolean, onClick: () -> Unit) {
    ToolbarAction(
        icon = if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
        label = if (favorite) MR.string.photobase_favorites_remove else MR.string.photobase_favorites_add,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
internal fun AlbumButton(enabled: Boolean, onClick: () -> Unit) = ToolbarAction(Icons.Outlined.LibraryAdd, MR.string.photobase_album_add, enabled, onClick)

// Icons only, so four fit a small phone; a long press says what each does.
@Composable
internal fun ToolbarAction(icon: ImageVector, label: StringResource, enabled: Boolean, onClick: () -> Unit) {
    val text = stringResource(label)
    WithTooltip(text) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(icon, contentDescription = text)
        }
    }
}

/** A picked or unpicked mark, on a tile or a day's header. */
@Composable
internal fun SelectionMark(picked: Boolean, unpickedTint: Color, modifier: Modifier = Modifier) {
    Icon(
        imageVector = if (picked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
        contentDescription = null,
        tint = if (picked) MaterialTheme.colorScheme.primary else unpickedTint,
        modifier = modifier,
    )
}

/** Why getting a photo's original for a share or a save failed; [otherwise] quotes the reason. */
private suspend fun originalFailed(kind: FailureKind, signIn: StringResource, noAccess: StringResource, otherwise: suspend () -> String): String =
    when (kind) {
        FailureKind.Network -> getString(MR.string.photobase_share_unreachable)
        FailureKind.Server -> getString(MR.string.photobase_share_busy)
        FailureKind.SessionExpired, FailureKind.NoDriveKey -> getString(signIn)
        FailureKind.PermissionDenied -> getString(noAccess)
        else -> otherwise()
    }

/** Says what a move, delete or heart did; a move or heart offers Undo. */
internal suspend fun SnackbarHostState.show(event: PhotoGalleryEvent, onAction: (PhotoGalleryUiAction) -> Unit) {
    val message = when (event) {
        is PhotoGalleryEvent.MoveFailed -> getString(MR.string.photobase_bin_failed)
        PhotoGalleryEvent.AlbumWriteFailed -> getString(MR.string.photobase_album_failed)
        PhotoGalleryEvent.CommentFailed -> getString(MR.string.photobase_comments_failed)
        PhotoGalleryEvent.CommentDeleteFailed -> getString(MR.string.photobase_comments_delete_failed)
        PhotoGalleryEvent.ShareMissing -> getString(MR.string.photobase_share_missing)
        PhotoGalleryEvent.ShareKeepsMetadata -> getString(MR.string.photobase_share_keeps_metadata)
        PhotoGalleryEvent.ShareOnlyOriginal -> getString(MR.string.photobase_share_only_original)
        is PhotoGalleryEvent.MomentShared -> getString(MR.string.photobase_moment_shared, event.recipient.label(getString(MR.string.you)))
        is PhotoGalleryEvent.MomentShareFailed -> originalFailed(
            event.kind, MR.string.photobase_share_sign_in, MR.string.photobase_share_no_access,
        ) { getString(MR.string.photobase_moment_share_failed, event.reason ?: getString(MR.string.error_unknown)) }
        is PhotoGalleryEvent.ShareFailed -> originalFailed(
            event.kind, MR.string.photobase_share_sign_in, MR.string.photobase_share_no_access,
        ) { getString(MR.string.photobase_share_failed, event.reason ?: getString(MR.string.error_unknown)) }
        is PhotoGalleryEvent.Saved -> getString(MR.string.file_saved_to, event.location)
        PhotoGalleryEvent.SaveMissing -> getString(MR.string.photobase_save_missing)
        PhotoGalleryEvent.SaveNotConverted -> getString(MR.string.photobase_save_not_converted)
        is PhotoGalleryEvent.SaveFailed -> originalFailed(
            event.kind, MR.string.photobase_save_sign_in, MR.string.photobase_save_no_access,
        ) { getString(MR.string.file_save_failed, event.reason ?: getString(MR.string.error_unknown)) }
        // The screen opens the share menu, or offers a refused save another way.
        is PhotoGalleryEvent.ShareReady, is PhotoGalleryEvent.SaveRefused -> return
        // The screen leaves the album.
        PhotoGalleryEvent.AlbumDeleted -> return
        is PhotoGalleryEvent.Moved -> buildList {
            val result = event.result
            if (result.done > 0) {
                val done = when (event.action) {
                    MoveAction.AddToAlbum -> MR.plurals.photobase_album_added
                    MoveAction.RemoveFromAlbum -> MR.plurals.photobase_album_removed
                    MoveAction.Favorite -> MR.plurals.photobase_favorites_added
                    MoveAction.Unfavorite -> MR.plurals.photobase_favorites_removed
                    MoveAction.Archive -> MR.plurals.photobase_archive_archived
                    MoveAction.Unarchive -> MR.plurals.photobase_archive_unarchived
                    MoveAction.MoveToBin -> MR.plurals.photobase_bin_moved
                    MoveAction.Restore -> MR.plurals.photobase_bin_restored
                    MoveAction.DeleteForGood, MoveAction.Empty -> MR.plurals.photobase_bin_deleted
                    MoveAction.ToTimeline -> MR.plurals.photobase_phone_folder_moved_to_timeline
                    MoveAction.BackToPhoneFolder -> MR.plurals.photobase_phone_folder_moved_back
                    MoveAction.AddToLibrary -> MR.plurals.photobase_library_added
                    MoveAction.OutOfLibrary -> MR.plurals.photobase_library_taken_out
                }
                add(getPluralString(done, result.done, result.done))
            }
            if (result.changedElsewhere > 0) add(getPluralString(MR.plurals.photobase_bin_changed_elsewhere, result.changedElsewhere, result.changedElsewhere))
            if (result.failed > 0) add(getPluralString(MR.plurals.photobase_bin_refused, result.failed, result.failed))
        }.joinToString(" ")
    }
    if (message.isEmpty()) return
    val undo = (event as? PhotoGalleryEvent.Moved)?.undo
    val answer = showSnackbar(
        message = message,
        actionLabel = undo?.let { getString(MR.string.action_undo) },
        duration = if (undo == null) SnackbarDuration.Short else SnackbarDuration.Long,
    )
    if (answer == SnackbarResult.ActionPerformed && undo != null) onAction(undo)
}
