package id.homebase.core.ui.screens.filesync

import id.homebase.resources.ok
import androidx.compose.material3.AlertDialog
import id.homebase.resources.filesync_kept_rest
import id.homebase.resources.filesync_computer_desktop_kept
import id.homebase.resources.filesync_desktops_kept
import id.homebase.resources.filesync_special_folder_kept
import id.homebase.resources.filesync_top_folder_nested_kept
import id.homebase.core.contacts.LocalPeopleNames
import id.homebase.core.contacts.PeopleNames
import androidx.compose.runtime.rememberUpdatedState
import id.homebase.core.ui.screens.privatedrive.SignInAgainLauncher
import id.homebase.core.widget.BusyIcon
import id.homebase.resources.filesync_restoring
import id.homebase.resources.filesync_unshare_failed
import id.homebase.resources.filesync_expiry_failed
import id.homebase.resources.filesync_group_failed
import id.homebase.resources.filesync_permission_still_missing
import id.homebase.resources.filesync_error_with_reason
import id.homebase.resources.filesync_error_unreachable
import id.homebase.resources.details
import id.homebase.api.client.ServerAnswer
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.core.widget.ServerAnswerDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import id.homebase.api.common.OdinId
import id.homebase.api.client.contacts.SealWait
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.chat.widget.preview.FilePreviewDialog
import id.homebase.common.util.formatBytes
import id.homebase.core.filesync.FilesyncRoleFolder
import id.homebase.core.ui.screens.vault.components.fileKindIcon
import id.homebase.core.util.FileKind
import id.homebase.core.util.formatMediumDate
import id.homebase.core.util.formatMediumDateNoYear
import id.homebase.core.util.formatTime
import id.homebase.core.util.formatTimestamp
import id.homebase.core.util.FileSystemHandler
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.showSavedTo
import id.homebase.resources.MR
import id.homebase.resources.filesync_desktops_description
import id.homebase.resources.filesync_root
import id.homebase.resources.filesync_archive_cancel
import id.homebase.resources.filesync_archive_damaged
import id.homebase.resources.filesync_archive_listing
import id.homebase.resources.filesync_archive_progress
import id.homebase.resources.filesync_cancel_download
import id.homebase.resources.filesync_changed_elsewhere
import id.homebase.resources.filesync_comment_failed
import id.homebase.resources.filesync_damaged
import id.homebase.resources.filesync_day_time
import id.homebase.resources.filesync_delete_check_failed
import id.homebase.resources.filesync_delete_failed
import id.homebase.resources.filesync_deleted
import id.homebase.resources.filesync_deleted_forever
import id.homebase.resources.filesync_download_failed
import id.homebase.resources.filesync_executable
import id.homebase.resources.filesync_file_count
import id.homebase.resources.filesync_folder_count
import id.homebase.resources.filesync_folder_failed
import id.homebase.resources.filesync_inherit_failed
import id.homebase.resources.filesync_move_check_failed
import id.homebase.resources.filesync_move_failed
import id.homebase.resources.filesync_move_sharing_failed
import id.homebase.resources.filesync_sync_sharer_failed
import id.homebase.resources.filesync_moved
import id.homebase.resources.filesync_peer_added
import id.homebase.resources.filesync_peer_added_many
import id.homebase.resources.filesync_peer_replaced_many
import id.homebase.resources.filesync_peer_retrying_many
import id.homebase.resources.filesync_peer_waiting_storage_many
import id.homebase.resources.filesync_peer_changed_first_many
import id.homebase.resources.filesync_peer_denied_many
import id.homebase.resources.filesync_peer_failed_many
import id.homebase.resources.filesync_peer_not_confirmed_many
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.getPluralString
import id.homebase.resources.filesync_peer_changed_first
import id.homebase.resources.filesync_peer_denied
import id.homebase.resources.filesync_peer_failed
import id.homebase.resources.filesync_peer_not_confirmed
import id.homebase.resources.filesync_peer_replaced
import id.homebase.resources.filesync_peer_retrying
import id.homebase.resources.filesync_peer_waiting_storage
import id.homebase.api.client.drives.files.TransferStatus
import id.homebase.resources.filesync_not_on_computers
import id.homebase.resources.filesync_open_failed
import id.homebase.resources.filesync_reaction_failed
import id.homebase.resources.filesync_recipient_not_added
import id.homebase.resources.filesync_recipient_not_reviewed
import id.homebase.resources.filesync_not_reviewed_by
import id.homebase.resources.filesync_not_sealed_until_private
import id.homebase.resources.filesync_not_sealed_yet
import id.homebase.resources.filesync_share_waiting
import id.homebase.resources.filesync_share_waiting_not_private
import id.homebase.resources.filesync_share_waiting_unreachable
import id.homebase.resources.filesync_share_not_told
import id.homebase.resources.filesync_stop_all_done
import id.homebase.resources.filesync_stop_all_failed
import id.homebase.resources.filesync_removed
import id.homebase.resources.filesync_restore
import id.homebase.resources.filesync_restore_failed
import id.homebase.resources.filesync_restore_try_again
import id.homebase.resources.filesync_restored
import id.homebase.resources.filesync_restored_into_recovered
import id.homebase.resources.filesync_restored_to_recovered
import id.homebase.resources.filesync_retry
import id.homebase.resources.filesync_role_folder_returns
import id.homebase.resources.filesync_share_failed
import id.homebase.resources.filesync_shared
import id.homebase.resources.filesync_shared_badge
import id.homebase.resources.filesync_group_gone
import id.homebase.resources.filesync_sharing_failed
import id.homebase.resources.filesync_too_large
import id.homebase.resources.filesync_too_large_here
import id.homebase.resources.filesync_totals
import id.homebase.resources.filesync_undo
import id.homebase.resources.filesync_upload_failed
import id.homebase.resources.storage_full_upload_failed
import id.homebase.resources.time_today
import id.homebase.resources.time_yesterday
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.files.Path
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.material.icons.outlined.MoveToInbox
import id.homebase.resources.filesync_added_by
import id.homebase.resources.filesync_upload_folder_deleted

// M3's disabled emphasis: a deleted item is shown but is no longer part of the folder.
private const val DELETED_ALPHA = 0.38f

internal fun FilesyncError.message(): StringResource = when (this) {
    FilesyncError.MoveFailed -> MR.string.filesync_move_failed
    FilesyncError.DownloadFailed -> MR.string.filesync_download_failed
    FilesyncError.TooLargeHere -> MR.string.filesync_too_large_here
    FilesyncError.Damaged -> MR.string.filesync_damaged
    FilesyncError.UploadFailed -> MR.string.filesync_upload_failed
    FilesyncError.TooLarge -> MR.string.filesync_too_large
    FilesyncError.StorageFull -> MR.string.storage_full_upload_failed
    FilesyncError.FolderFailed -> MR.string.filesync_folder_failed
    FilesyncError.RestoreFailed -> MR.string.filesync_restore_failed
    FilesyncError.DeleteFailed -> MR.string.filesync_delete_failed
    FilesyncError.DeleteCheckFailed -> MR.string.filesync_delete_check_failed
    FilesyncError.ReactionFailed -> MR.string.filesync_reaction_failed
    FilesyncError.CommentFailed -> MR.string.filesync_comment_failed
    FilesyncError.SharingFailed -> MR.string.filesync_sharing_failed
    FilesyncError.GroupGone -> MR.string.filesync_group_gone
    FilesyncError.InheritFailed -> MR.string.filesync_inherit_failed
    FilesyncError.MoveCheckFailed -> MR.string.filesync_move_check_failed
    FilesyncError.MoveSharingFailed -> MR.string.filesync_move_sharing_failed
    FilesyncError.SyncChoiceFailed -> MR.string.filesync_sync_sharer_failed
    FilesyncError.UnshareFailed -> MR.string.filesync_unshare_failed
    FilesyncError.StopAllFailed -> MR.string.filesync_stop_all_failed
    FilesyncError.ExpiryFailed -> MR.string.filesync_expiry_failed
    FilesyncError.GroupFailed -> MR.string.filesync_group_failed
    FilesyncError.PermissionStillMissing -> MR.string.filesync_permission_still_missing
    FilesyncError.FolderDeleted -> MR.string.filesync_upload_folder_deleted
}

internal val FilesyncRowInset = 8.dp
internal val FilesyncTileSize = 40.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun animatedRowColor(target: Color): Color =
    animateColorAsState(target, MaterialTheme.motionScheme.defaultEffectsSpec()).value

/** Opens a page turning sharing on needs; one the platform won't open goes to [onBlocked]. */
@Composable
internal fun rememberSharingPageOpener(signIn: SignInAgainLauncher, onBlocked: (FilesyncSharingPage) -> Unit): (FilesyncSharingPage) -> Unit {
    val handler by rememberUpdatedState(getUriHandler())
    val blocked by rememberUpdatedState(onBlocked)
    return remember(signIn) {
        { page ->
            when (page.kind) {
                FilesyncSharingPage.Kind.SignIn -> if (!signIn.tryOpen(page.url)) blocked(page)
                FilesyncSharingPage.Kind.Permission -> handler.openUrl(page.url) { blocked(page) }
            }
        }
    }
}

/** Hands finished downloads to the OS or a preview, and shows every message a Filesync screen can get. */
@Composable
internal fun FilesyncEventsEffect(
    events: Flow<FilesyncUiEvent>,
    snackbarHostState: SnackbarHostState,
    onOpenWebDrop: () -> Unit = {},
    onSendToChat: (path: String, name: String) -> Unit = { _, _ -> },
    onUndoRemove: (Set<Uuid>) -> Unit = {},
    onOpenSharingPage: (FilesyncSharingPage) -> Unit = {},
    fileSystemHandler: FileSystemHandler = getUriHandler(),
    onPreviewGone: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // The event collector below outlives a composition; it reads the names current when an event lands.
    val names by rememberUpdatedState(LocalPeopleNames.current)
    fun show(message: StringResource) {
        scope.launch { snackbarHostState.showSnackbar(getString(message)) }
    }
    var answerShown by remember { mutableStateOf<ServerAnswer?>(null) }
    // Outside the dialog: closing it on Copy must not cancel the copy's confirmation.
    val copy = rememberCopyToClipboard(snackbarHostState)
    answerShown?.let { ServerAnswerDialog(it, onCopy = copy, onDismiss = { answerShown = null }) }
    // The newest failure replaces the last, shown or waiting; other snackbars (an Undo) are left alone.
    val lastError = remember { arrayOfNulls<Job>(1) }
    fun showError(event: FilesyncUiEvent.Error) {
        lastError[0]?.cancel()
        lastError[0] = scope.launch {
            val text = getString(event.error.message())
            val told = when {
                event.reason != null -> getString(MR.string.filesync_error_with_reason, text, event.reason)
                event.unreachable -> getString(MR.string.filesync_error_unreachable, text)
                else -> text
            }
            val details = event.answer?.let { getString(MR.string.details) }
            val result = snackbarHostState.showSnackbar(told, details, duration = if (details != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) answerShown = event.answer
        }
    }
    fun showAbout(message: StringResource, people: List<OdinId>) {
        scope.launch { snackbarHostState.showSnackbar(getString(message, names.of(people))) }
    }
    var preview by remember { mutableStateOf<FilesyncPreviewFile?>(null) }
    preview?.let { file -> FilePreviewDialog(file.path, file.name, file.kind, onClose = { preview = null }, onGone = onPreviewGone) }
    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                is FilesyncUiEvent.PreviewFile -> preview = event.file
                is FilesyncUiEvent.OpenFile -> fileSystemHandler.openFile(
                    Path(event.path),
                    showChooser = false,
                    onError = { show(MR.string.filesync_open_failed) },
                )
                is FilesyncUiEvent.SaveFile -> fileSystemHandler.saveFile(
                    Path(event.path),
                    event.name,
                    deleteAfter = true,
                    onSuccess = { location -> scope.launch { snackbarHostState.showSavedTo(location) } },
                    onError = { error -> scope.launch { snackbarHostState.showSaveFailed(error.message) } },
                )
                is FilesyncUiEvent.ShareFile -> fileSystemHandler.shareFile(
                    Path(event.path),
                    onError = { show(MR.string.filesync_share_failed) },
                )
                FilesyncUiEvent.OpenWebDrop -> onOpenWebDrop()
                is FilesyncUiEvent.SendToChat -> onSendToChat(event.path, event.name)
                is FilesyncUiEvent.OpenOwnerConsole -> fileSystemHandler.openUrl(event.url)
                is FilesyncUiEvent.OpenSharingPage -> onOpenSharingPage(event.page)
                is FilesyncUiEvent.Error -> showError(event)
                is FilesyncUiEvent.Notice -> show(
                    when (event.notice) {
                        FilesyncNotice.Restored -> MR.string.filesync_restored
                        FilesyncNotice.RestoredToRecovered -> MR.string.filesync_restored_to_recovered
                        FilesyncNotice.RestoredIntoRecovered -> MR.string.filesync_restored_into_recovered
                        FilesyncNotice.DeletedForever -> MR.string.filesync_deleted_forever
                        FilesyncNotice.ChangedElsewhere -> MR.string.filesync_changed_elsewhere
                        FilesyncNotice.TryAgainSoon -> MR.string.filesync_restore_try_again
                        FilesyncNotice.Shared -> MR.string.filesync_shared
                    }
                )
                is FilesyncUiEvent.Removed -> scope.launch {
                    val undo = snackbarHostState.showSnackbar(getString(MR.string.filesync_removed), actionLabel = getString(MR.string.filesync_undo))
                    if (undo == SnackbarResult.ActionPerformed) onUndoRemove(event.nodeIds)
                }
                is FilesyncUiEvent.Moved -> scope.launch {
                    snackbarHostState.showSnackbar(getString(MR.string.filesync_moved, event.folderName ?: getString(MR.string.filesync_root)))
                }
                is FilesyncUiEvent.ArchiveDamaged -> scope.launch {
                    snackbarHostState.showSnackbar(getString(MR.string.filesync_archive_damaged, event.name))
                }
                is FilesyncUiEvent.NotAdded -> showAbout(if (event.reviewFirst) MR.string.filesync_recipient_not_reviewed else MR.string.filesync_recipient_not_added, event.recipients)
                is FilesyncUiEvent.NotSealedYet ->
                    showAbout(if (event.untilPrivate) MR.string.filesync_not_sealed_until_private else MR.string.filesync_not_sealed_yet, listOf(event.owner))
                is FilesyncUiEvent.Waiting -> showAbout(
                    when (event.why) {
                        SealWait.NoDrive -> MR.string.filesync_share_waiting
                        SealWait.NotPrivate -> MR.string.filesync_share_waiting_not_private
                        SealWait.Unreachable -> MR.string.filesync_share_waiting_unreachable
                    },
                    event.recipients,
                )
                is FilesyncUiEvent.NotReviewedBy -> showAbout(MR.string.filesync_not_reviewed_by, listOf(event.owner))
                is FilesyncUiEvent.NotTold -> showAbout(MR.string.filesync_share_not_told, event.recipients)
                is FilesyncUiEvent.StoppedSharing -> scope.launch {
                    snackbarHostState.showSnackbar(getString(MR.string.filesync_stop_all_done, names[event.audience]))
                }
                is FilesyncUiEvent.PeerSent -> scope.launch { snackbarHostState.showSnackbar(event.outcomes.message(names)) }
            }
        }
    }
}

/** What a member write's outcome tells: [one] of a file, [many] of several told at once. */
internal enum class FilesyncPeerMessage(val one: StringResource, val many: PluralStringResource) {
    Added(MR.string.filesync_peer_added, MR.plurals.filesync_peer_added_many),
    Replaced(MR.string.filesync_peer_replaced, MR.plurals.filesync_peer_replaced_many),
    Retrying(MR.string.filesync_peer_retrying, MR.plurals.filesync_peer_retrying_many),
    WaitingForStorage(MR.string.filesync_peer_waiting_storage, MR.plurals.filesync_peer_waiting_storage_many),
    ChangedFirst(MR.string.filesync_peer_changed_first, MR.plurals.filesync_peer_changed_first_many),
    Denied(MR.string.filesync_peer_denied, MR.plurals.filesync_peer_denied_many),
    Failed(MR.string.filesync_peer_failed, MR.plurals.filesync_peer_failed_many),
    NotConfirmed(MR.string.filesync_peer_not_confirmed, MR.plurals.filesync_peer_not_confirmed_many),
}

internal val FilesyncPeerOutcome.message: FilesyncPeerMessage
    get() = when (this) {
        is FilesyncPeerOutcome.Delivered -> if (send.isUpdate) FilesyncPeerMessage.Replaced else FilesyncPeerMessage.Added
        is FilesyncPeerOutcome.Retrying ->
            if (status == TransferStatus.RecipientIdentityOutOfStorage) FilesyncPeerMessage.WaitingForStorage else FilesyncPeerMessage.Retrying
        is FilesyncPeerOutcome.Refused -> when (status) {
            TransferStatus.RecipientIdentityReturnedVersionTagMismatch -> FilesyncPeerMessage.ChangedFirst
            TransferStatus.RecipientIdentityReturnedAccessDenied -> FilesyncPeerMessage.Denied
            else -> FilesyncPeerMessage.Failed
        }
        is FilesyncPeerOutcome.NotConfirmed -> FilesyncPeerMessage.NotConfirmed
    }

private suspend fun List<FilesyncPeerOutcome>.message(names: PeopleNames): String {
    val first = first()
    val owner = names[first.send.owner]
    return if (size == 1) getString(first.message.one, first.send.name, owner) else getPluralString(first.message.many, size, size, owner)
}

/** One node in any Filesync list; among live ones a deleted node is dimmed, but its [trailing] action is not. */
@Composable
internal fun FilesyncNodeRow(
    node: FilesyncNode,
    details: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    dimDeleted: Boolean = true,
    // A checkbox in the icon's place while picking rows; null shows the icon.
    checked: Boolean? = null,
    shared: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    val deleted = dimDeleted && node.removedMs != null
    val container = animatedRowColor(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
    val rounded = Modifier.padding(horizontal = FilesyncRowInset).clip(MaterialTheme.shapes.medium).then(modifier)
    ListItem(
        modifier = if (checked == null) rounded else rounded.semantics { toggleableState = ToggleableState(checked) },
        colors = ListItemDefaults.colors(containerColor = container),
        supportingContent = { if (details.isNotEmpty()) Text(details) },
        leadingContent = {
            if (checked == null) {
                FileTypeTile(node, deleted = deleted)
            } else {
                Box(modifier = Modifier.size(FilesyncTileSize), contentAlignment = Alignment.Center) { SelectBox(ToggleableState(checked)) }
            }
        },
        trailingContent = trailing,
    ) { NodeName(node, ringColor = container, deleted = deleted, maxLines = 2, shared = shared) }
}

@Composable
internal fun NodeName(
    node: FilesyncNode,
    ringColor: Color,
    modifier: Modifier = Modifier,
    deleted: Boolean = false,
    maxLines: Int = 1,
    // On the name alone, not the badges or the space after it.
    nameModifier: Modifier = Modifier,
    textDecoration: TextDecoration? = null,
    shared: Boolean = false,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = node.name,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (node.isFolder) FontWeight.SemiBold else FontWeight.Medium,
            color = if (deleted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
            // Colour alone would leave a deleted row readable as live; the strike survives any theme.
            textDecoration = if (deleted) TextDecoration.LineThrough + (textDecoration ?: TextDecoration.None) else textDecoration,
            modifier = Modifier.weight(1f, fill = false).then(nameModifier),
        )
        if (shared) {
            Icon(
                Icons.Outlined.People,
                contentDescription = stringResource(MR.string.filesync_shared_badge),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        node.addedBy?.let { by ->
            Icon(
                Icons.Outlined.MoveToInbox,
                contentDescription = stringResource(MR.string.filesync_added_by, LocalPeopleNames.current[by]),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        if (node.executable) NameBadge(stringResource(MR.string.filesync_executable))
        if (node.notOnComputers) NameBadge(stringResource(MR.string.filesync_not_on_computers))
        if (node.tags.isNotEmpty()) TagDots(node.tags, ringColor)
    }
}

@Composable
internal fun FileTypeTile(node: FilesyncNode, modifier: Modifier = Modifier, size: Dp = FilesyncTileSize, deleted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val kind = node.kind
    val (container, content) = when {
        node.isFolder -> colors.primaryContainer to colors.primary
        kind == FileKind.Image || kind == FileKind.Video || kind == FileKind.Audio -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier = modifier
            .then(if (deleted) Modifier.alpha(DELETED_ALPHA) else Modifier)
            .size(size)
            .clip(shape)
            .background(container)
            .border(1.dp, colors.outlineVariant, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = when {
                node.role != null -> roleFolderIcon(node.role)
                node.isDesktops -> Icons.Outlined.DesktopWindows
                else -> node.kind?.let(::fileKindIcon) ?: Icons.Outlined.Folder
            },
            // A plain folder may share its name: only the icon tells the computers' one apart.
            contentDescription = if (node.isDesktops) stringResource(MR.string.filesync_desktops_description) else null,
            tint = content,
            modifier = Modifier.size(size * 0.55f),
        )
    }
}

private fun roleFolderIcon(role: FilesyncRoleFolder): ImageVector = when (role) {
    FilesyncRoleFolder.Documents -> Icons.AutoMirrored.Outlined.LibraryBooks
    FilesyncRoleFolder.Pictures -> Icons.Outlined.PhotoLibrary
    FilesyncRoleFolder.Music -> Icons.Outlined.LibraryMusic
    FilesyncRoleFolder.Videos -> Icons.Outlined.VideoLibrary
    FilesyncRoleFolder.Downloads -> Icons.Outlined.Download
}

// Each dot is ringed in [ringColor] so overlapping neighbours stay apart.
@Composable
private fun TagDots(tags: List<FilesyncTag>, ringColor: Color) {
    val names = tags.joinToString(", ") { it.name }
    Box(modifier = Modifier.semantics { contentDescription = names }) {
        tags.forEachIndexed { index, tag ->
            TagDot(tag, Modifier.padding(start = 7.dp * index).border(2.dp, ringColor, CircleShape).padding(2.dp), size = 10.dp)
        }
    }
}

@Composable
internal fun TagDot(tag: FilesyncTag, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val colour = tag.colour?.let { FinderTagColors.of(it) }
    val dot = Modifier.size(size).clip(CircleShape)
    Box(
        modifier = modifier.then(
            if (colour != null) dot.background(colour) else dot.border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
        )
    )
}

@Composable
internal fun TagChip(tag: FilesyncTag, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TagDot(tag)
            Text(tag.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NameBadge(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** A file's size and date, nothing for a folder; a deleted node says when it was deleted instead. */
@Composable
internal fun nodeDetails(node: FilesyncNode): String {
    if (node.removed) {
        return node.shownRemovedMs?.let { deletedAt(formatTimestamp(Instant.fromEpochMilliseconds(it))) } ?: stringResource(MR.string.filesync_deleted)
    }
    if (node.isFolder) return ""
    return listOfNotNull(
        node.sizeBytes?.let { formatBytes(it) },
        node.modifiedMs?.let { formatDayTime(it) },
    ).joinToString(" · ")
}

@Composable
internal fun formatDayTime(ms: Long): String {
    val instant = Instant.fromEpochMilliseconds(ms)
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(zone).date
    val date = instant.toLocalDateTime(zone).date
    return when (today.toEpochDays() - date.toEpochDays()) {
        0L -> stringResource(MR.string.filesync_day_time, stringResource(MR.string.time_today), formatTime(instant))
        1L -> stringResource(MR.string.filesync_day_time, stringResource(MR.string.time_yesterday), formatTime(instant))
        else -> if (date.year == today.year) formatMediumDateNoYear(instant) else formatMediumDate(instant)
    }
}

@Composable
internal fun deletedAt(time: String): String =
    stringResource(MR.string.filesync_deleted) + " · " + time

/** The name of the folder [parentId], or of the top level. */
@Composable
internal fun folderName(parentId: Uuid, names: Map<Uuid, String>): String =
    names[parentId] ?: stringResource(MR.string.filesync_root)

/** [icon], or the download's progress, which cancels it when tapped. */
@Composable
internal fun TransferButton(progress: Float?, icon: ImageVector, label: StringResource, onClick: () -> Unit, onCancel: () -> Unit) {
    if (progress != null) {
        CancelTransferButton(progress, onCancel)
    } else {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = stringResource(label))
        }
    }
}

@Composable
internal fun CancelTransferButton(progress: Float, onCancel: () -> Unit) {
    val cancelLabel = stringResource(MR.string.filesync_cancel_download)
    IconButton(onClick = onCancel, modifier = Modifier.semantics { contentDescription = cancelLabel }) {
        CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(24.dp))
    }
}

@Composable
internal fun RestoreButton(enabled: Boolean = true, busy: Boolean = false, onRestore: () -> Unit) {
    IconButton(onClick = onRestore, enabled = enabled && !busy) {
        if (busy) BusyIcon(MR.string.filesync_restoring)
        else Icon(Icons.Outlined.RestoreFromTrash, contentDescription = stringResource(MR.string.filesync_restore))
    }
}

/** A list's first load, failed load and empty states; [content] once there's something to show. */
@Composable
internal fun FilesyncListBody(
    isEmpty: Boolean,
    isLoading: Boolean,
    loadFailed: Boolean,
    failedMessage: StringResource,
    emptyMessage: StringResource,
    // Null when trying again can't help.
    onRetry: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    when {
        isEmpty && isLoading -> CenteredBox { CircularProgressIndicator() }
        isEmpty && loadFailed -> RetryMessage(failedMessage, onRetry)
        isEmpty -> CenteredBox {
            Text(
                text = stringResource(emptyMessage),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        else -> content()
    }
}

@Composable
internal fun RetryMessage(message: StringResource, onRetry: (() -> Unit)?) {
    CenteredBox {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(message), textAlign = TextAlign.Center)
            if (onRetry != null) TextButton(onClick = onRetry) { Text(stringResource(MR.string.filesync_retry)) }
        }
    }
}

@Composable
internal fun CenteredBox(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

/** Finder's tag colours by filesync's `c`, 1 grey … 7 orange; they're data, so the same in light and dark. */
internal object FinderTagColors {
    private val colours = listOf(
        Color(0xFF8E8E93), // grey
        Color(0xFF34C759), // green
        Color(0xFFAF52DE), // purple
        Color(0xFF007AFF), // blue
        Color(0xFFFFCC00), // yellow
        Color(0xFFFF3B30), // red
        Color(0xFFFF9500), // orange
    )

    fun of(c: Int): Color? = colours.getOrNull(c - 1)
}

@Composable
internal fun namedPlural(plural: PluralStringResource, nodes: List<FilesyncNode>): String? = pluralOfNames(plural, nodes.map { it.name })

@Composable
internal fun pluralOfNames(plural: PluralStringResource, names: List<String>): String? =
    names.takeIf { it.isNotEmpty() }?.let { pluralStringResource(plural, it.size, it.size, it.joinToString(", ")) }

/** Each kind of special folder has its own way out. */
@Composable
internal fun keptFoldersText(folders: List<FilesyncNode>, restFollows: Boolean): String = listOfNotNull(
    namedPlural(MR.plurals.filesync_special_folder_kept, folders.filter { it.role != null && it.atTop }),
    stringResource(MR.string.filesync_desktops_kept).takeIf { folders.any { it.isDesktops && it.atTop } },
    namedPlural(MR.plurals.filesync_top_folder_nested_kept, folders.filter { it.isTopFolder && !it.atTop }),
    namedPlural(MR.plurals.filesync_computer_desktop_kept, folders.filter { it.isComputerDesktop }),
    stringResource(MR.string.filesync_kept_rest).takeIf { restFollows },
).joinToString("\n\n")

@Composable
internal fun KeptFoldersDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.ok)) } },
    )
}

// Deleting one lasts only while no computer syncs it: one that does makes it again.
@Composable
internal fun specialFoldersReturn(nodes: List<FilesyncNode>): String =
    namedPlural(MR.plurals.filesync_role_folder_returns, nodes.filter { it.isSpecial })?.let { "\n\n" + it }.orEmpty()

/** A checkbox without the 48dp touch minimum, so it fits a row's icon place; the row does the picking. */
@Composable
internal fun SelectBox(state: ToggleableState) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        TriStateCheckbox(state = state, onClick = null)
    }
}

@Composable
internal fun totalsLabel(totals: FilesyncTotals): String = stringResource(
    MR.string.filesync_totals,
    pluralStringResource(MR.plurals.filesync_folder_count, totals.folders, totals.folders),
    pluralStringResource(MR.plurals.filesync_file_count, totals.files, totals.files),
    formatBytes(totals.bytes),
)

/** A line saying how far a long Drive job has got, over its bar; [fraction] null while the total isn't known. */
@Composable
internal fun FilesyncProgressBar(label: String, fraction: Float?, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** A ZIP being made: how far it has got, and a way to stop it. */
@Composable
internal fun FilesyncArchiveBar(transfer: FilesyncTransfer, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val total = transfer.totalBytes
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilesyncProgressBar(
            label = if (total == null) {
                stringResource(MR.string.filesync_archive_listing)
            } else {
                stringResource(MR.string.filesync_archive_progress, formatBytes((transfer.progress * total).toLong()), formatBytes(total))
            },
            fraction = transfer.progress.takeIf { total != null && total > 0L },
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onCancel) {
            Icon(Icons.Default.Close, contentDescription = stringResource(MR.string.filesync_archive_cancel))
        }
    }
}
