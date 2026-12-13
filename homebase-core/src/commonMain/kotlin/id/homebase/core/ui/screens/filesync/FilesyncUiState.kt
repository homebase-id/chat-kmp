package id.homebase.core.ui.screens.filesync

import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.filePreviewKind
import androidx.compose.runtime.Immutable
import id.homebase.api.client.lostConnection
import id.homebase.api.client.ServerAnswer
import id.homebase.api.client.serverAnswer
import id.homebase.api.client.serverReason
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.util.isMobile
import id.homebase.core.util.isWeb
import io.github.vinceglb.filekit.PlatformFile
import id.homebase.api.common.OdinId
import kotlin.uuid.Uuid

/** One step of the breadcrumb trail; [name] is null for the top level, [removedMs] set when it's in Recently deleted. */
@Immutable
data class FilesyncCrumb(val nodeId: Uuid, val name: String?, val removedMs: Long? = null) {
    /** Named `.hbsync`: computers leave it out, with all in it. */
    val notOnComputers: Boolean get() = name != null && FilesyncNames.key(name) == FilesyncNames.stateFolderKey
}

/** A download under way: of the node [nodeId], or of a ZIP when null, whose [totalBytes] are known once it's listed. */
@Immutable
data class FilesyncTransfer(val nodeId: Uuid?, val progress: Float = 0f, val totalBytes: Long? = null) {
    val isZip: Boolean get() = nodeId == null
}

internal fun FilesyncTransfer?.progressOf(nodeId: Uuid): Float? = this?.takeIf { it.nodeId == nodeId }?.progress

/** [ownedCopy]: [path] is the app's own copy, deleted once the upload is done with it. */
@Immutable
data class FilesyncPickedFile(val path: String, val name: String, val modifiedMs: Long?, val ownedCopy: Boolean)

/** [id] is also the node's uniqueId and [name] the free name chosen on the first attempt; both are kept for retries. [progress] is null until bytes move. */
@Immutable
data class FilesyncUpload(
    val id: Uuid,
    val parentId: Uuid,
    val file: FilesyncPickedFile,
    val name: String? = null,
    val progress: Float? = null,
    val failed: Boolean = false,
    /** Whose folder it goes to, when not this identity's own. */
    val owner: OdinId? = null,
)

@Immutable
data class FilesyncMovePicker(
    val nodes: List<FilesyncNode>,
    val path: List<FilesyncCrumb>,
    val folders: List<FilesyncNode> = emptyList(),
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    /** Files shared from another app, uploaded into the folder picked instead of [nodes] being moved. */
    val incoming: List<PlatformFile> = emptyList(),
) {
    private val movingIds = nodes.mapTo(HashSet()) { it.nodeId }

    /** A folder being moved can't take itself: it isn't opened, and nothing moves below it. */
    fun isMoving(folderId: Uuid): Boolean = folderId in movingIds

    // Moved into a folder computers leave out, an item is deleted on every computer that synced it.
    val canMoveHere: Boolean
        get() = !loading && !loadFailed && path.none { isMoving(it.nodeId) || it.notOnComputers } &&
            (incoming.isNotEmpty() || nodes.any { it.parentId != path.last().nodeId }) &&
            // A top folder below the top may only go back to it; a folder in Desktops is a computer's, which only it makes.
            (nodes.none { it.isTopFolder } || path.last().nodeId == FilesyncProtocol.RootNodeId) &&
            (incoming.isNotEmpty() || nodes.any { !it.isFolder } || !inDesktops)

    val inDesktops: Boolean get() = path.last().nodeId == FilesyncProtocol.DesktopsNodeId
}

@Immutable
data class FilesyncUiState(
    val installed: Boolean? = null,
    val checkFailed: Boolean = false,
    val setupInitiated: Boolean = false,
    val path: List<FilesyncCrumb> = emptyList(),
    val nodes: List<FilesyncNode> = emptyList(),
    val isLoading: Boolean = false,
    val loadFailed: Boolean = false,
    /** The load failed for want of the drive's key on this device. */
    val keyMissing: Boolean = false,
    val transfer: FilesyncTransfer? = null,
    val showDeleted: Boolean = false,
    val sort: FilesyncSort = FilesyncSort(),
    val query: String = "",
    val tagFilter: String? = null,
    val selection: FilesyncSelection = FilesyncSelection(),
    // Derived by withNodes() and arrange(); kept here so a recomposition or a keystroke doesn't redo them.
    val folderTags: List<FilesyncTag> = emptyList(),
    val visible: List<FilesyncNode> = emptyList(),
    val totals: FilesyncTotals = FilesyncTotals(),
    val privateDrive: PrivateDriveState = PrivateDriveState(),
    /** Asked about before they go to Recently deleted. */
    val confirmDelete: List<FilesyncNode>? = null,
    /** Special folders a delete left alone because they hold something, found before the confirmation or during it. */
    val keptFolders: FilesyncKept? = null,
    /** Special folders in a delete being checked for contents; a second delete is ignored meanwhile. */
    val checkingDelete: Boolean = false,
    val restoring: Set<Uuid> = emptySet(),
    val movePicker: FilesyncMovePicker? = null,
    /** What Share asks a target for. */
    val shareChooser: FilesyncShareChoice? = null,
    /** The reactions and comments of the file the info pane shows. */
    val discussion: FilesyncDiscussion? = null,
    val sharing: FilesyncSharingState = FilesyncSharingState(),
) {
    val selecting: Boolean get() = selection.ids.isNotEmpty()

    /** The people listed below the root's own nodes, opened like folders; a search or tag filter hides them. */
    val rootSharers: List<OdinId> get() = if (path.size == 1 && query.isBlank() && tagFilter == null) sharing.sharers else emptyList()

    /** The selected nodes in the order shown. */
    val selected: List<FilesyncNode> by lazy(LazyThreadSafetyMode.NONE) {
        if (selecting) visible.filter { it.nodeId in selection.ids } else emptyList()
    }

    val selectedTotals: FilesyncTotals by lazy(LazyThreadSafetyMode.NONE) { selected.totals() }

    /** The deleted nodes among [selected], which Restore takes. */
    val selectedRemovedIds: Set<Uuid> by lazy(LazyThreadSafetyMode.NONE) { selected.removedIds() }

    /** The selection's nodes that aren't in Recently deleted. */
    val liveSelected: List<FilesyncNode> by lazy(LazyThreadSafetyMode.NONE) { selected.filter { it.removedMs == null } }

    /** What the selection offers, in the order shown: a ZIP of its live nodes, and Restore for its deleted ones. */
    val bulkActions: List<FilesyncBulkAction> by lazy(LazyThreadSafetyMode.NONE) {
        val live = liveSelected.isNotEmpty()
        FilesyncBulkAction.entries.filter { action ->
            when (action) {
                FilesyncBulkAction.Share, FilesyncBulkAction.Download -> live
                FilesyncBulkAction.Move -> liveSelected.any { it.movable }
                FilesyncBulkAction.Delete -> live && !inDeletedFolder
                FilesyncBulkAction.Restore -> selectedRemovedIds.isNotEmpty()
            }
        }
    }

    val inDeletedFolder: Boolean get() = path.lastOrNull()?.removedMs != null

    /** No retry: only for the failure it can't help, and only while the banner offers the sign-in. */
    val signInNotRetry: Boolean get() = keyMissing && privateDrive.needsSignIn

    /** Only the computers make folders in Desktops: each is one computer's Desktop. */
    val inDesktops: Boolean get() = path.lastOrNull()?.nodeId == FilesyncProtocol.DesktopsNodeId

    /** One download at a time; a move, delete or restore can go alongside. */
    fun isEnabled(bulk: FilesyncBulkAction): Boolean =
        transfer == null || bulk in WRITES

    /** The selected node when it's the only one. */
    val selectedOne: FilesyncNode? get() = selected.singleOrNull()

    val visibleIds: List<Uuid> by lazy(LazyThreadSafetyMode.NONE) { visible.map { it.nodeId } }

    fun withNodes(nodes: List<FilesyncNode>): FilesyncUiState = copy(nodes = nodes, folderTags = nodes.distinctTags())

    fun arrange(): FilesyncUiState {
        // A tag no longer in the folder can't be clicked off in the sidebar.
        val tagFilter = tagFilter?.takeIf { name -> folderTags.any { it.name == name } }
        val visible = nodes.arranged(sort, query, tagFilter)
        return copy(
            visible = visible,
            totals = visible.totals(),
            tagFilter = tagFilter,
            selection = selection.keptIn(visible.map { it.nodeId }),
        )
    }
}

data class FilesyncSharingPage(val kind: Kind, val url: String) {
    enum class Kind { SignIn, Permission }
}

/** Sharing files with people, and what they share with this identity. */
@Immutable
data class FilesyncSharingState(
    /** Signed in to Filesync as well, which sharing writes as. */
    val on: Boolean = false,
    val turningOn: Boolean = false,
    /** Signed in, and Filesync still lacks a permission only the owner's page grants. */
    val needsPermission: Boolean = false,
    /** A press didn't open its page: said until the next one. */
    val pageFailed: Boolean = false,
    /** Asks whom to share these files with. */
    val shareWith: List<FilesyncNode>? = null,
    /** Null until read; empty then needs the owner's permission. */
    val offered: List<FilesyncAccess>? = null,
    val offerFailed: Boolean = false,
    val sending: Boolean = false,
    /** The audience everything shared with is being ended for, by its id. */
    val stoppingAll: String? = null,
    /** A file and the audience whose sharing of it is being stopped or changed: busy until it ends. */
    val working: Set<Pair<Uuid, String>> = emptySet(),
    /** Who the file the info pane shows is shared with; null until loaded. */
    val sharedWith: FilesyncSharedWith? = null,
    /** The people who have files for this identity. */
    val sharers: List<OdinId> = emptyList(),
    /** The sharers whose files this identity's computers sync. */
    val syncedSharers: Set<OdinId> = emptySet(),
    /** Whose shared files are shown. */
    val sharer: OdinId? = null,
    /** The folder of theirs shown, below what they share at the top. */
    val sharerPath: List<FilesyncCrumb> = emptyList(),
    /** Null while they load. */
    val sharedFiles: List<FilesyncNode>? = null,
    val sharedFilesFailed: Boolean = false,
    /** The sharer's folder shown takes new files from this identity. */
    val canAddHere: Boolean = false,
    /** The sharer's files shown that this identity may replace. */
    val editableIds: Set<Uuid> = emptySet(),
    /** The nodes of the folder shown that are shared with anyone now. */
    val sharedIds: Set<Uuid> = emptySet(),
    /** The groups and people this identity shares files with. */
    val recipients: List<FilesyncAudience> = emptyList(),
    /** Those of [recipients] something is shared with now: the ones listed beside the files. */
    val sharedWithNow: List<FilesyncAudience> = emptyList(),
    /** Whom this identity's shared files are shown for. */
    val recipient: FilesyncAudience? = null,
    /** Null while they load. */
    val recipientFiles: List<FilesyncOutgoingShare>? = null,
    val recipientFilesFailed: Boolean = false,
    /** Who'd stop seeing what's being moved, asked about before it moves. */
    val losingAccess: List<OdinId>? = null,
) {
    val viewing: Boolean get() = sharer != null || recipient != null

    /** Whose "Sync to my computers" is shown: the sharer's, at the top of what they share. */
    val syncSwitchFor: OdinId? get() = sharer?.takeIf { sharerPath.isEmpty() }
}

@Immutable
data class FilesyncOutgoingShare(val node: FilesyncNode, val access: FilesyncAccess, val expiresAt: Long?)

@Immutable
data class FilesyncSharedWith(val nodeId: Uuid, val recipients: List<FilesyncShareRecipient>? = null, val failed: Boolean = false)

/** A downloaded file shown in the app: [path] is its copy in the cache, thrown away when the preview closes. */
data class FilesyncPreviewFile(val path: String, val name: String, val kind: FilePreviewKind)

enum class FilesyncBulkAction { Share, Download, Move, Delete, Restore }

/** The file dialog: what it asks about, and where each can go. */
@Immutable
data class FilesyncShareChoice(val nodes: List<FilesyncNode>, val targets: List<FilesyncShareTarget>)

/** What the file dialog offers, in the order shown: where a file, or a ZIP of several, goes. */
enum class FilesyncShareTarget { Preview, Open, Person, Chat, WebDrop, Download, OtherApp;

    companion object {
        // A browser can't hand a file to an app; other apps to share with are only on phones.
        fun offered(nodes: List<FilesyncNode>, withPeople: Boolean = true, opening: Boolean = false): List<FilesyncShareTarget> = entries.filter { target ->
            when (target) {
                Person -> withPeople
                Preview -> opening && nodes.singleFile?.previewable == true
                Open -> opening && !isWeb() && nodes.singleFile != null
                OtherApp -> isMobile()
                else -> true
            }
        }
    }
}

internal val FilesyncNode.previewable: Boolean get() = filePreviewKind(null, name, sizeBytes) != null

private val WRITES = setOf(FilesyncBulkAction.Move, FilesyncBulkAction.Delete, FilesyncBulkAction.Restore)

sealed interface FilesyncUiAction {
    data object SetupClicked : FilesyncUiAction
    data object Paused : FilesyncUiAction
    data object Resumed : FilesyncUiAction
    data object SetupLeft : FilesyncUiAction
    data object Dismissed : FilesyncUiAction
    data object RetryCheck : FilesyncUiAction
    data object Refresh : FilesyncUiAction
    data object NavigateUp : FilesyncUiAction
    data class NavigateToCrumb(val index: Int) : FilesyncUiAction
    data class OpenFolder(val path: List<FilesyncCrumb>) : FilesyncUiAction
    data class NodeClicked(val node: FilesyncNode) : FilesyncUiAction
    data class SendTo(val node: FilesyncNode, val target: FilesyncShareTarget) : FilesyncUiAction
    data class AskShare(val nodes: List<FilesyncNode>, val opening: Boolean = false) : FilesyncUiAction
    data class ShareTo(val target: FilesyncShareTarget) : FilesyncUiAction
    data object DismissShare : FilesyncUiAction
    data object CancelTransfer : FilesyncUiAction
    data class PreviewGone(val path: String) : FilesyncUiAction
    data class FilesPicked(val files: List<PlatformFile>) : FilesyncUiAction
    data class CreateFolder(val name: String) : FilesyncUiAction
    data class CreateFolderInPicker(val name: String) : FilesyncUiAction
    data class RetryUpload(val id: Uuid) : FilesyncUiAction
    data class DismissUpload(val id: Uuid) : FilesyncUiAction
    data object ToggleShowDeleted : FilesyncUiAction
    data class Restore(val nodeIds: Set<Uuid>) : FilesyncUiAction
    data class SortBy(val key: FilesyncSortKey) : FilesyncUiAction
    /** The tag already filtered on clears the filter. */
    data class FilterTag(val name: String) : FilesyncUiAction
    data class Select(val nodeId: Uuid, val mode: FilesyncSelectMode = FilesyncSelectMode.Only) : FilesyncUiAction
    data object SelectAll : FilesyncUiAction
    data object ClearSelection : FilesyncUiAction
    /** Shift+arrow when [extend]. */
    data class MoveSelection(val by: Int, val extend: Boolean = false) : FilesyncUiAction
    /** [bulk] on the selection: its live nodes as one ZIP, or its deleted ones restored. */
    data class Bulk(val bulk: FilesyncBulkAction) : FilesyncUiAction
    data class AskDelete(val nodes: List<FilesyncNode>) : FilesyncUiAction
    data object ConfirmDelete : FilesyncUiAction
    data object DismissKeptFolders : FilesyncUiAction
    data object DismissDelete : FilesyncUiAction
    data class AskMove(val nodes: List<FilesyncNode>) : FilesyncUiAction
    data object ConfirmLosingAccess : FilesyncUiAction
    data object DismissLosingAccess : FilesyncUiAction
    data class MovePickerOpen(val folder: FilesyncNode) : FilesyncUiAction
    data class MovePickerToCrumb(val index: Int) : FilesyncUiAction
    data object ConfirmMove : FilesyncUiAction
    data object DismissMove : FilesyncUiAction
    data object MakePrivate : FilesyncUiAction
    data object SignInAgain : FilesyncUiAction
    /** The info pane shows [nodeId]: its reactions and comments load once. */
    data class ShowDiscussion(val nodeId: Uuid) : FilesyncDiscussionAction
    /** Adds [emoji] as one of the user's reactions, or takes it away if it is one. */
    data class ToggleReaction(val emoji: String) : FilesyncDiscussionAction
    data object SendComment : FilesyncDiscussionAction
    /** The info pane shows [nodeId]: who it's shared with loads. */
    data class ShowSharedWith(val nodeId: Uuid) : FilesyncDiscussionAction
    data class Unshare(val node: FilesyncNode, val recipient: FilesyncAudience) : FilesyncDiscussionAction
    data class SharingPageBlocked(val page: FilesyncSharingPage) : FilesyncUiAction
    data class ShareWithConnection(val nodes: List<FilesyncNode>) : FilesyncUiAction
    data class ShareWith(val audience: FilesyncAudience, val access: FilesyncAccess, val expiry: FilesyncExpiry, val note: String) : FilesyncUiAction
    data class ShareWithNewGroup(val name: String, val members: List<OdinId>, val access: FilesyncAccess, val expiry: FilesyncExpiry, val note: String) : FilesyncUiAction

    /** A share's chat message was opened: [sharer]'s files, or this identity's own share with [circleId] when null. */
    data class OpenFromChat(val sharer: OdinId?, val circleId: Uuid) : FilesyncUiAction
    data object DismissShareWith : FilesyncUiAction
    data class OpenSharer(val sharer: OdinId) : FilesyncUiAction
    data class SetSharerSync(val sharer: OdinId, val sync: Boolean) : FilesyncUiAction
    data object CloseShareView : FilesyncUiAction
    data class OpenSharedFolder(val path: List<FilesyncCrumb>) : FilesyncUiAction
    data class OpenRecipient(val recipient: FilesyncAudience) : FilesyncUiAction
    data class SetGroupMembers(val group: FilesyncAudience.Group, val members: List<OdinId>) : FilesyncUiAction
    data class StopSharing(val nodeId: Uuid) : FilesyncUiAction
    data object StopSharingAll : FilesyncUiAction
    data class ChangeExpiry(val nodeId: Uuid, val expiry: FilesyncExpiry) : FilesyncUiAction
    data class SaveShared(val node: FilesyncNode) : FilesyncUiAction
    /** Into the sharer's folder shown. */
    data class AddToShared(val files: List<PlatformFile>) : FilesyncUiAction
    data class ReplaceShared(val node: FilesyncNode, val file: PlatformFile) : FilesyncUiAction
}

/** What the info pane does in place: the phone's info sheet stays open for these. */
sealed interface FilesyncDiscussionAction : FilesyncUiAction

/** [rest] leaves out a folder that a kept one is in. */
data class FilesyncKept(val folders: List<FilesyncNode>, val rest: List<FilesyncNode> = emptyList())

enum class FilesyncError {
    MoveFailed, DownloadFailed, Damaged, UploadFailed, TooLarge, TooLargeHere, StorageFull, FolderFailed, RestoreFailed, DeleteFailed, DeleteCheckFailed,
    SignInAgainFailed, ReactionFailed, CommentFailed, SharingFailed, InheritFailed,
    MoveCheckFailed, MoveSharingFailed, SyncChoiceFailed, UnshareFailed, StopAllFailed, ExpiryFailed, GroupFailed, GroupGone, PermissionStillMissing,
}

/** What a finished restore or delete tells the user; [ChangedElsewhere] when some items were skipped. */
enum class FilesyncNotice { Restored, RestoredToRecovered, RestoredIntoRecovered, DeletedForever, ChangedElsewhere, TryAgainSoon, Shared }

internal fun FilesyncError.dueTo(e: Throwable) =
    FilesyncUiEvent.Error(this, e.serverReason(), e.serverAnswer(), unreachable = e.lostConnection())

sealed interface FilesyncUiEvent {
    data class OpenFile(val path: String) : FilesyncUiEvent
    data class PreviewFile(val file: FilesyncPreviewFile) : FilesyncUiEvent
    data class SaveFile(val path: String, val name: String) : FilesyncUiEvent
    data class ShareFile(val path: String) : FilesyncUiEvent
    data class SendToChat(val path: String, val name: String) : FilesyncUiEvent
    data object OpenWebDrop : FilesyncUiEvent
    data class OpenSignIn(val url: String) : FilesyncUiEvent
    data class OpenOwnerConsole(val url: String) : FilesyncUiEvent
    /** Answered with [FilesyncUiAction.SharingPageBlocked] when the platform won't open it. */
    data class OpenSharingPage(val page: FilesyncSharingPage) : FilesyncUiEvent
    /** [reason] is the server's own words, when it gave any (UI_BEHAVIORS.md §3). */
    data class Error(
        val error: FilesyncError,
        val reason: String? = null,
        val answer: ServerAnswer? = null,
        val unreachable: Boolean = false,
    ) : FilesyncUiEvent
    /** [recipients] couldn't be added to the circle shared with. */
    data class NotAdded(val recipients: List<OdinId>) : FilesyncUiEvent
    /** [owner] shared files with this identity but hasn't reviewed it, so they can't be opened yet. */
    data class NotReviewedBy(val owner: OdinId) : FilesyncUiEvent

    /** [owner] shared files with this identity before it had a Filesync drive; their app hasn't sealed the key here yet. */
    data class NotSealedYet(val owner: OdinId) : FilesyncUiEvent

    /** Shared, but [recipients] haven't set up Filesync: they get the key once they have, the next time this app is online ([FilesyncShareUpkeep]). */
    data class Waiting(val recipients: List<OdinId>) : FilesyncUiEvent

    /** Shared, but the chat message telling [recipients] didn't go out. */
    data class NotTold(val recipients: List<OdinId>) : FilesyncUiEvent
    data class StoppedSharing(val audience: FilesyncAudience) : FilesyncUiEvent
    data class Notice(val notice: FilesyncNotice) : FilesyncUiEvent
    /** [name] failed its hash check, so the ZIP holding it was thrown away. */
    data class ArchiveDamaged(val name: String) : FilesyncUiEvent
    /** Gone to Recently deleted, and back with Undo. */
    data class Removed(val nodeIds: Set<Uuid>) : FilesyncUiEvent
    data class Moved(val folderName: String?) : FilesyncUiEvent
    /** Of one owner's, all told the same. */
    data class PeerSent(val outcomes: List<FilesyncPeerOutcome>) : FilesyncUiEvent
}
