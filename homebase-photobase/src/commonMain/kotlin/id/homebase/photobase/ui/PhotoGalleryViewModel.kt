package id.homebase.photobase.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.lostConnection
import id.homebase.api.client.serverReason
import id.homebase.api.sync.DriveState
import id.homebase.api.video.isHlsVideo
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoAlbum
import id.homebase.photobase.gallery.PhotoAlbumList
import id.homebase.photobase.gallery.PhotoAlbumSource
import id.homebase.photobase.RecordGoneException
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.gallery.PhotoMoveResult
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.PhotoShelf
import id.homebase.photobase.gallery.StatusMove
import id.homebase.photobase.gallery.PhotoBand
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.PhotoGallerySource
import id.homebase.photobase.gallery.librarySynced
import id.homebase.photobase.gallery.syncedSoFar
import id.homebase.photobase.gallery.toGalleryItem
import id.homebase.upload.MediaExport
import kotlin.math.abs
import kotlin.time.Instant
import id.homebase.photobase.info.PhotoInfoSource
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import id.homebase.photobase.social.PhotoActionService
import id.homebase.photobase.social.PhotoComment
import id.homebase.photobase.social.PhotoCommentsService
import id.homebase.photobase.social.PhotoReactions
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PhotoGalleryUiState(
    /** Records the running drive sync has brought in so far, or null when it isn't running. The grid may already show what's held. */
    val syncedSoFar: Int? = null,
    /** Until then an empty grid doesn't mean nothing is backed up. */
    val librarySynced: Boolean = false,
    val newestFirst: Boolean = true,
    /** The photo open full screen; by id, so photos arriving while it's open don't move it. */
    val openedFileId: Uuid? = null,
    /** The days whose headers are read, by day, newest first within each. */
    val loaded: Map<Int, List<PhotoGalleryItem>> = emptyMap(),
    val countFailed: Boolean = false,
    /** The photos picked for the toolbar's actions, by id, so photos arriving don't change which. */
    val selected: Set<Uuid> = emptySet(),
    /** A move or delete is on its way to the server. */
    val busy: Boolean = false,
    val deletingComments: Set<Uuid> = emptySet(),
    /** The photo being made into the file for the share menu. */
    val sharing: Uuid? = null,
    /** The photo whose Share sheet is open, asking the size and the location. */
    val shareOffer: PhotoGalleryItem? = null,
    val saving: Uuid? = null,
    val momentShare: MomentShareDraft? = null,
) {
    val isSyncing: Boolean get() = syncedSoFar != null
    val selecting: Boolean get() = selected.isNotEmpty()

    /** What every picked photo is, as far as the days held show. */
    fun picked(): PickedPhotos {
        val held = loaded.values.asSequence().flatten().filter { it.fileId in selected }.toList()
        val all = held.isNotEmpty() && held.size == selected.size
        return PickedPhotos(
            favorites = all && held.all { it.favorite },
            archived = all && held.all { it.archived },
            addableToLibrary = all && held.all { it.addableToLibrary },
            held = all,
        )
    }
}

data class PickedPhotos(
    val favorites: Boolean = false,
    val archived: Boolean = false,
    val addableToLibrary: Boolean = false,
    /** Every picked photo is in the days read, so an action that needs each one's file can start. */
    val held: Boolean = false,
)

/** Share as moment's sheet: the selection when it opened, the chats, the one chosen, and whether it's sending. */
data class MomentShareDraft(
    val items: List<PhotoGalleryItem>,
    val recipients: List<RecipientGroupModel>,
    val chosen: RecipientModel? = null,
    val sending: Boolean = false,
)

/** A copy from an app that only its albums show. */
internal val PhotoGalleryItem.addableToLibrary: Boolean get() = band == PhotoBand.FromApp && !shownOnShelf

enum class MoveAction { Archive, Unarchive, MoveToBin, Restore, DeleteForGood, Empty, Favorite, Unfavorite, AddToAlbum, RemoveFromAlbum, ToTimeline, BackToPhoneFolder, AddToLibrary, OutOfLibrary }

sealed interface PhotoGalleryEvent {
    data class Moved(val action: MoveAction, val result: PhotoMoveResult, val undo: PhotoGalleryUiAction? = null) : PhotoGalleryEvent
    /** Nothing is known to have changed: the request didn't get through. */
    data class MoveFailed(val action: MoveAction) : PhotoGalleryEvent
    data object AlbumDeleted : PhotoGalleryEvent
    data object AlbumWriteFailed : PhotoGalleryEvent
    data object CommentFailed : PhotoGalleryEvent
    data object CommentDeleteFailed : PhotoGalleryEvent
    data class ShareReady(val path: String) : PhotoGalleryEvent
    data object ShareMissing : PhotoGalleryEvent
    /** Location off, but this file's metadata can't be stripped: nothing went. */
    data object ShareKeepsMetadata : PhotoGalleryEvent
    /** Standard or HD, but no smaller copy can be made: only Original can go. */
    data object ShareOnlyOriginal : PhotoGalleryEvent
    data class ShareFailed(val kind: FailureKind, val reason: String?) : PhotoGalleryEvent
    data class MomentShared(val recipient: RecipientModel) : PhotoGalleryEvent
    data class MomentShareFailed(val kind: FailureKind, val reason: String?) : PhotoGalleryEvent
    /** How a save ended: shown by the gallery, or by the app ([OutlivedSaves]) once the gallery has gone. */
    sealed interface SaveOutcome : PhotoGalleryEvent
    data class Saved(val location: String) : SaveOutcome
    /** The device's album refused it (Android 9 without storage access, iOS without Photos access); it's offered another way. */
    data class SaveRefused(val refused: AlbumSaveResult.Refused) : SaveOutcome
    data object SaveMissing : SaveOutcome
    /** A video kept as HLS that couldn't be made into an MP4. */
    data object SaveNotConverted : SaveOutcome
    data class SaveFailed(val kind: FailureKind, val reason: String?) : SaveOutcome
}

sealed interface PhotoGalleryUiAction {
    data object Refresh : PhotoGalleryUiAction
    data object ThumbnailShown : PhotoGalleryUiAction
    data object ToggleSort : PhotoGalleryUiAction
    /** Count the library's days again, after a count failed. */
    data object Retry : PhotoGalleryUiAction
    /** The first and last day on screen, in either order. */
    data class Showing(val first: Int, val last: Int) : PhotoGalleryUiAction
    /** Tapped in the grid, or swiped to in the viewer. */
    data class Open(val item: PhotoGalleryItem) : PhotoGalleryUiAction
    data object CloseViewer : PhotoGalleryUiAction


    /** A long press, or a tap while selecting. */
    data class ToggleSelected(val fileId: Uuid) : PhotoGalleryUiAction
    /** All of a day's photos, or none if all are picked. */
    data class ToggleDay(val day: Int) : PhotoGalleryUiAction
    data object ClearSelection : PhotoGalleryUiAction
    /** The selection, from this gallery's shelf, or in a tagged gallery from each photo's own. */
    data class MoveSelected(val to: PhotoShelf) : PhotoGalleryUiAction
    /** One photo, from the viewer. */
    data class MovePhotoToBin(val fileId: Uuid) : PhotoGalleryUiAction
    data object DeleteForGood : PhotoGalleryUiAction
    data object EmptyBin : PhotoGalleryUiAction
    /** Out of a phone folder or the apps' band onto the timeline; a null [fileId], from the toolbar, means the selection. */
    data class ToTimeline(val fileId: Uuid? = null) : PhotoGalleryUiAction
    data class PutBack(val moved: Map<Uuid, StatusMove>) : PhotoGalleryUiAction
    /** A null [fileId], from the toolbar, means the selection. */
    data class SetFavorite(val favorite: Boolean, val fileId: Uuid? = null) : PhotoGalleryUiAction
    /** Puts [tag], a heart or an album, back on [fileIds], or takes it off them again. */
    data class UndoTag(val tag: Uuid, val fileIds: Set<Uuid>, val on: Boolean) : PhotoGalleryUiAction
    data class AddSelectedToAlbum(val albumId: Uuid, val fileId: Uuid? = null) : PhotoGalleryUiAction
    data class AddSelectedToNewAlbum(val name: String, val fileId: Uuid? = null) : PhotoGalleryUiAction
    /** From this gallery's album. */
    data object RemoveSelectedFromAlbum : PhotoGalleryUiAction
    data class RenameAlbum(val name: String) : PhotoGalleryUiAction
    data object DeleteAlbum : PhotoGalleryUiAction
    data class ToggleReaction(val photoId: Uuid, val emoji: String) : PhotoGalleryUiAction
    data class ToggleCommentReaction(val comment: PhotoComment, val emoji: String) : PhotoGalleryUiAction
    data class PostComment(val photoId: Uuid, val body: String) : PhotoGalleryUiAction
    data class EditComment(val commentId: Uuid, val versionTag: Uuid, val body: String) : PhotoGalleryUiAction
    data class DeleteComment(val commentId: Uuid) : PhotoGalleryUiAction
    data class Share(val item: PhotoGalleryItem) : PhotoGalleryUiAction
    data class ShareAs(val choice: ShareChoice) : PhotoGalleryUiAction
    data object DismissShare : PhotoGalleryUiAction
    data class Save(val item: PhotoGalleryItem) : PhotoGalleryUiAction
    /** The selection, from the toolbar. */
    data object ShareAsMoment : PhotoGalleryUiAction
    /** Null goes back to the list of chats. */
    data class ChooseMomentChat(val recipient: RecipientModel?) : PhotoGalleryUiAction
    data class ShareMoment(val description: String) : PhotoGalleryUiAction
    data object DismissMomentShare : PhotoGalleryUiAction
}

/**
 * The [gallery]'s days from [libraryDays], and the headers of the days on screen and a margin around them from [source].
 * A day whose count changes is read again; [refresh] asks the drive to sync now.
 */
class PhotoGalleryViewModel(
    private val source: PhotoGallerySource,
    private val mover: PhotoMover,
    val gallery: PhotoGallery = PhotoGallery.Library,
    private val refresh: () -> Unit = {},
    driveState: Flow<DriveState?> = flowOf(DriveState.Completed()),
    libraryDays: Flow<LibraryDays> = emptyFlow(),
    touchedDays: Flow<Map<Int, List<HomebaseFile>>?> = emptyFlow(),
    countFailed: Flow<Boolean> = flowOf(false),
    private val recount: suspend () -> Unit = {},
    // One at a time, off Main: the first screen's composing mustn't hold up reading it. Owns counted and stale.
    private val reading: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    // The app's: leaving the Bin mustn't stop an Empty halfway. Null runs it on the view model's own.
    private val moveScope: CoroutineScope? = null,
    private val albumSource: PhotoAlbumSource? = null,
    phoneFolders: PhotoAlbumList? = null,
    momentAlbums: PhotoAlbumList? = null,
    val photoInfo: PhotoInfoSource? = null,
    private val comments: PhotoCommentsService? = null,
    private val actions: PhotoActionService? = null,
    /** Null when the server has no file for the photo. */
    private val exportForShare: (suspend (PhotoGalleryItem, ShareChoice) -> String?)? = null,
    private val saveToDevice: (suspend (PhotoGalleryItem) -> AlbumSaveResult)? = null,
    /** Takes a save's outcome the gallery left before it landed; false when it can't. */
    private val outlived: (PhotoGalleryEvent.SaveOutcome) -> Boolean = OutlivedSaves::offer,
    /** Deletes a refused save's file nothing took: it's the decrypted original. */
    private val discardRefused: (AlbumSaveResult.Refused) -> Unit = {},
    private val momentShare: PhotoMomentShare? = null,
) : ViewModel() {
    val canShare: Boolean get() = exportForShare != null
    val canShareAsMoment: StateFlow<Boolean> = momentShare?.enabled ?: MutableStateFlow(false)
    val canSave: Boolean get() = saveToDevice != null

    private val shelf = gallery.shelf
    private val album = gallery as? PhotoGallery.Album

    /** Every album, to add photos to one; null until read. */
    val albums: StateFlow<List<PhotoAlbum>?> = albumSource?.albums ?: MutableStateFlow(null)

    /** This album's or phone folder's name, null until read or for a gallery that isn't one. */
    val albumName: StateFlow<String?> = when (gallery) {
        is PhotoGallery.Album -> gallery.id to albums
        is PhotoGallery.PhoneFolder -> phoneFolders?.let { gallery.id to it.albums }
        is PhotoGallery.MomentsAlbum -> momentAlbums?.let { gallery.id to it.albums }
        else -> null
    }?.let { (id, named) ->
        named.map { list -> list?.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    } ?: MutableStateFlow(null)
    val canComment: Boolean get() = comments != null && actions != null

    fun commentsOf(photoId: Uuid): Flow<List<PhotoComment>> = comments?.commentsOf(photoId)?.flowOn(Dispatchers.Default) ?: emptyFlow()

    fun reactionsOf(photoId: Uuid): Flow<PhotoReactions> = actions?.reactionsOf(photoId)?.flowOn(Dispatchers.Default) ?: emptyFlow()

    fun reactionsOf(comment: PhotoComment): Flow<PhotoReactions> = actions?.reactionsOf(comment)?.flowOn(Dispatchers.Default) ?: emptyFlow()

    private var counted: LibraryDays? = null
    private val stale = mutableSetOf<Int>()
    // The days being read right now: a change to one of them mustn't be lost when the read lands.
    private var inFlight: Set<Int> = emptySet()

    private val _uiState = MutableStateFlow(PhotoGalleryUiState())
    val uiState: StateFlow<PhotoGalleryUiState> = _uiState.asStateFlow()

    // Kept until the screen takes them: one that lands while the screen is away is shown when it's back.
    // A save outlives the screen: what it sends after onCleared, or left waiting then, goes to the app instead.
    private val _events = Channel<PhotoGalleryEvent>(Channel.BUFFERED) { event ->
        if (event is PhotoGalleryEvent.SaveOutcome && !outlived(event)) (event as? PhotoGalleryEvent.SaveRefused)?.let { discardRefused(it.refused) }
    }
    val events: Flow<PhotoGalleryEvent> = _events.receiveAsFlow()

    init {
        // Deleted on another device: once the albums are read without it, there's nothing here to show.
        album?.let { shown -> viewModelScope.launch { albums.first { list -> list != null && list.none { it.id == shown.id } }; leaveAlbum() } }
    }

    // Main only. Its own delete and the albums read without it both say so: the screen must leave once.
    private var albumLeft = false

    private suspend fun leaveAlbum() {
        if (albumLeft) return
        albumLeft = true
        _events.send(PhotoGalleryEvent.AlbumDeleted)
    }
    private val moveLock = Mutex()
    // Main only.
    private var pending = 0

    // Not a data class: setting an equal window again must read again, after a count changed.
    private class Window(val first: Int, val last: Int)

    private val window = MutableStateFlow<Window?>(null)
    private val opened = TimeSource.Monotonic.markNow()
    private var firstDaysLogged = false
    private var thumbnailsShown = 0

    /** Every day of the library that has photos; counted from the gallery's opening, and kept current while it's shown. */
    // Last of the fields: it starts collecting here, on another thread, and onLibrary uses the ones above.
    val library: StateFlow<LibraryDays?> = libraryDays
        .onEach(::onLibrary)
        .flowOn(reading)
        .stateIn(viewModelScope, FromOpeningWhileShown, null)

    init {
        viewModelScope.launch {
            driveState.collect { state ->
                _uiState.update { it.copy(syncedSoFar = state.syncedSoFar(), librarySynced = state.librarySynced()) }
            }
        }
        viewModelScope.launch { countFailed.collect { failed -> _uiState.update { it.copy(countFailed = failed) } } }
        // Conflated, not latest: a read can't stop partway through its parse, and the days it brings are nearby.
        viewModelScope.launch(reading) { window.filterNotNull().conflate().collect { read(it) } }
        // Every change to a day's photos is touched: a count that changed, and one that didn't because a photo was
        // replaced, or one taken away and another added.
        viewModelScope.launch(reading) {
            touchedDays.collect { byDay ->
                val loaded = _uiState.value.loaded
                if (byDay == null) {
                    // A full count, on every reconnect: a big day is read again only if it no longer holds its count,
                    // since what arrives live merges into it.
                    val library = counted
                    stale += inFlight + loaded.filter { (day, items) ->
                        items.size <= READ_WHOLE_DAY_UP_TO || library == null || library.countOf(day) != items.size
                    }.keys
                } else {
                    for ((day, files) in byDay) {
                        val held = loaded[day]
                        when {
                            day in inFlight -> stale += day
                            held == null -> Unit
                            // A backup adds to today every few seconds: reading a big day again each time costs seconds.
                            held.size > READ_WHOLE_DAY_UP_TO -> merge(day, files)
                            else -> stale += day
                        }
                    }
                }
                window.value = window.value?.let { Window(it.first, it.last) }
            }
        }
    }

    // The view model's scope, not the app's: what it ends in is a share menu only this screen can open.
    private fun share(choice: ShareChoice) {
        val export = exportForShare ?: return
        val item = _uiState.value.shareOffer ?: return
        if (_uiState.value.sharing != null) return
        _uiState.update { it.copy(shareOffer = null, sharing = item.fileId) }
        viewModelScope.launch {
            try {
                val path = export(item, choice)
                _events.send(if (path != null) PhotoGalleryEvent.ShareReady(path) else PhotoGalleryEvent.ShareMissing)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MediaExport.MetadataKept) {
                _events.send(PhotoGalleryEvent.ShareKeepsMetadata)
            } catch (e: MediaExport.NoSmallerCopy) {
                _events.send(PhotoGalleryEvent.ShareOnlyOriginal)
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "share of ${item.fileId} not prepared" }
                _events.send(PhotoGalleryEvent.ShareFailed(FailureKind.of(e), e.serverReason() ?: e.message))
            } finally {
                _uiState.update { it.copy(sharing = null) }
            }
        }
    }

    // The app's scope where there is one: a save the person started finishes even if they leave.
    private fun save(item: PhotoGalleryItem) {
        val saveIt = saveToDevice ?: return
        if (_uiState.value.saving != null) return
        _uiState.update { it.copy(saving = item.fileId) }
        (moveScope ?: viewModelScope).launch {
            try {
                when (val saved = saveIt(item)) {
                    is AlbumSaveResult.Saved -> _events.send(PhotoGalleryEvent.Saved(saved.location))
                    is AlbumSaveResult.Refused -> _events.send(PhotoGalleryEvent.SaveRefused(saved))
                    AlbumSaveResult.WriteFailed ->
                        _events.send(if (item.payload.isHlsVideo) PhotoGalleryEvent.SaveNotConverted else PhotoGalleryEvent.SaveMissing)
                    AlbumSaveResult.Cancelled -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable: a failed browser download throws a JsException, which isn't an Exception.
                Logger.w(tag = TAG, throwable = e) { "save of ${item.fileId} failed" }
                // An IOException counts as Network, but one writing the file on the device isn't the connection's.
                val kind = FailureKind.of(e).let { if (it == FailureKind.Network && !e.lostConnection()) FailureKind.Other else it }
                try {
                    _events.send(PhotoGalleryEvent.SaveFailed(kind, e.serverReason() ?: e.message))
                } finally {
                    // Reported, then rethrown, even when the send can't be: an Error isn't an ordinary failure.
                    if (e is Error) throw e
                }
            } finally {
                _uiState.update { it.copy(saving = null) }
            }
        }
    }

    private fun openMomentShare() {
        val share = momentShare?.takeIf { it.enabled.value } ?: return
        val state = _uiState.value
        if (state.momentShare != null || !state.picked().held) return
        val items = state.loaded.values.flatten().filter { it.fileId in state.selected }
        _uiState.update { it.copy(momentShare = MomentShareDraft(items, share.recipients())) }
    }

    // The app's scope where there is one: a send the person started finishes even if they leave.
    private fun shareMoment(description: String) {
        val share = momentShare ?: return
        val draft = _uiState.value.momentShare ?: return
        val recipient = draft.chosen ?: return
        if (draft.sending) return
        _uiState.update { it.copy(momentShare = draft.copy(sending = true)) }
        (moveScope ?: viewModelScope).launch {
            var shared = false
            try {
                if (share.share(recipient, description, draft.items)) {
                    shared = true
                    val sent = draft.items.mapTo(HashSet()) { it.fileId }
                    _uiState.update { it.copy(momentShare = null, selected = it.selected - sent) }
                    _events.send(PhotoGalleryEvent.MomentShared(recipient))
                } else {
                    _events.send(PhotoGalleryEvent.ShareMissing)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "moment of ${draft.items.size} photos not shared" }
                _events.send(PhotoGalleryEvent.MomentShareFailed(FailureKind.of(e), e.serverReason() ?: e.message))
            } finally {
                if (!shared) _uiState.update { state -> state.copy(momentShare = state.momentShare?.copy(sending = false)) }
            }
        }
    }

    // A save outcome the screen never took goes to the app (onUndeliveredElement).
    override fun onCleared() {
        _events.cancel()
    }

    fun onAction(action: PhotoGalleryUiAction) {
        when (action) {
            is PhotoGalleryUiAction.Save -> save(action.item)
            is PhotoGalleryUiAction.Share -> if (exportForShare != null && _uiState.value.sharing == null) {
                _uiState.update { it.copy(shareOffer = action.item) }
            }
            is PhotoGalleryUiAction.ShareAs -> share(action.choice)
            PhotoGalleryUiAction.DismissShare -> _uiState.update { it.copy(shareOffer = null) }
            PhotoGalleryUiAction.ShareAsMoment -> openMomentShare()
            is PhotoGalleryUiAction.ChooseMomentChat -> _uiState.update { state ->
                state.copy(momentShare = state.momentShare?.takeUnless { it.sending }?.copy(chosen = action.recipient) ?: state.momentShare)
            }
            is PhotoGalleryUiAction.ShareMoment -> shareMoment(action.description)
            PhotoGalleryUiAction.DismissMomentShare -> _uiState.update { state ->
                if (state.momentShare?.sending == true) state else state.copy(momentShare = null)
            }
            PhotoGalleryUiAction.Refresh -> {
                refresh()
                window.value = window.value?.let { Window(it.first, it.last) }
            }
            PhotoGalleryUiAction.Retry -> viewModelScope.launch { recount() }
            PhotoGalleryUiAction.ThumbnailShown -> logThumbnailShown()
            PhotoGalleryUiAction.ToggleSort -> _uiState.update { it.copy(newestFirst = !it.newestFirst) }
            is PhotoGalleryUiAction.Showing -> window.value = Window(action.first, action.last)
            is PhotoGalleryUiAction.Open -> _uiState.update { it.copy(openedFileId = action.item.fileId) }
            PhotoGalleryUiAction.CloseViewer -> _uiState.update { it.copy(openedFileId = null) }
            is PhotoGalleryUiAction.ToggleSelected -> _uiState.update { state ->
                state.copy(selected = if (action.fileId in state.selected) state.selected - action.fileId else state.selected + action.fileId)
            }
            is PhotoGalleryUiAction.ToggleDay -> _uiState.update { state ->
                val day = state.loaded[action.day].orEmpty().mapTo(HashSet()) { it.fileId }
                state.copy(selected = if (state.selected.containsAll(day)) state.selected - day else state.selected + day)
            }
            PhotoGalleryUiAction.ClearSelection -> _uiState.update { it.copy(selected = emptySet()) }
            is PhotoGalleryUiAction.MoveSelected -> takeSelection()?.let { moveTo(it, action.to, restoreSelection = true) }
            is PhotoGalleryUiAction.MovePhotoToBin -> moveTo(setOf(action.fileId), PhotoShelf.Bin)
            PhotoGalleryUiAction.DeleteForGood -> takeSelection()?.let { runMove(MoveAction.DeleteForGood, it, restoreSelection = true) { ids -> deleteForGood(ids) } }
            PhotoGalleryUiAction.EmptyBin -> runMove(MoveAction.Empty, emptySet()) { empty() }
            is PhotoGalleryUiAction.ToTimeline -> (action.fileId?.let(::setOf) ?: takeSelection())?.let { ids ->
                runMove(MoveAction.ToTimeline, ids, restoreSelection = action.fileId == null, undo = { PhotoGalleryUiAction.PutBack(it.moved) }) { toTimeline(it) }
            }
            is PhotoGalleryUiAction.PutBack -> action.moved.values.firstOrNull()?.let { first ->
                runMove(moveActionOf(StatusMove(first.to, first.from)), action.moved.keys) { putBack(action.moved) }
            }
            is PhotoGalleryUiAction.SetFavorite -> (action.fileId?.let(::setOf) ?: takeSelection())?.let { ids ->
                setTag(PhotobaseProtocol.FavoriteTag, action.favorite, ids, restoreSelection = action.fileId == null, undoable = true)
            }
            is PhotoGalleryUiAction.UndoTag -> setTag(action.tag, action.on, action.fileIds, restoreSelection = false, undoable = false)
            is PhotoGalleryUiAction.AddSelectedToAlbum -> (action.fileId?.let(::setOf) ?: takeSelection())?.let {
                setTag(action.albumId, true, it, restoreSelection = action.fileId == null, undoable = true)
            }
            is PhotoGalleryUiAction.AddSelectedToNewAlbum -> albumSource?.let { albums ->
                (action.fileId?.let(::setOf) ?: takeSelection())?.let { addToNewAlbum(albums, action.name, it, restoreSelection = action.fileId == null) }
            }
            PhotoGalleryUiAction.RemoveSelectedFromAlbum -> album?.let { album -> takeSelection()?.let { setTag(album.id, false, it, restoreSelection = true, undoable = true) } }
            // The new name shows when the sync brings the album back.
            is PhotoGalleryUiAction.RenameAlbum -> albumWrite(leave = false) { rename(it, action.name) }
            PhotoGalleryUiAction.DeleteAlbum -> albumWrite(leave = true) { delete(it) }
            is PhotoGalleryUiAction.ToggleReaction -> actions?.let { social { it.toggleReaction(action.photoId, action.emoji) } }
            is PhotoGalleryUiAction.ToggleCommentReaction -> actions?.let {
                social {
                    it.toggleReaction(action.comment, action.emoji)
                    comments?.refresh(action.comment.photoId)
                }
            }
            is PhotoGalleryUiAction.PostComment -> comments?.let { social { it.post(action.photoId, action.body.trim()) } }
            is PhotoGalleryUiAction.EditComment -> comments?.let { social { it.edit(action.commentId, action.versionTag, action.body.trim()) } }
            is PhotoGalleryUiAction.DeleteComment -> comments?.let { service ->
                val id = action.commentId
                _uiState.update { it.copy(deletingComments = it.deletingComments + id) }
                // Kept on success: the row stays until the re-read that drops it, which waits on the server.
                social(PhotoGalleryEvent.CommentDeleteFailed) {
                    try {
                        service.delete(id)
                    } catch (e: Exception) {
                        _uiState.update { it.copy(deletingComments = it.deletingComments - id) }
                        throw e
                    }
                }
            }
        }
    }

    // The app's scope, like a move: a comment sent as the screen closes must still be queued.
    private fun social(failed: PhotoGalleryEvent = PhotoGalleryEvent.CommentFailed, write: suspend () -> Unit) {
        (moveScope ?: viewModelScope).launch {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "comment or reaction not written" }
                _events.send(failed)
            }
        }
    }

    private fun addToNewAlbum(albums: PhotoAlbumSource, name: String, ids: Set<Uuid>, restoreSelection: Boolean) {
        var made: Uuid? = null
        runMove(MoveAction.AddToAlbum, ids, restoreSelection, undo = { result -> made?.let { PhotoGalleryUiAction.UndoTag(it, result.written, on = false) } }) {
            tagShown(albums.create(name).also { made = it }, on = true, it)
        }
    }

    private fun albumWrite(leave: Boolean, write: suspend PhotoAlbumSource.(Uuid) -> Unit) {
        val albums = albumSource ?: return
        val id = album?.id ?: return
        runLocked {
            try {
                albums.write(id)
                if (leave) leaveAlbum()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RecordGoneException) {
                Logger.i(tag = TAG) { "album $id was deleted elsewhere" }
                leaveAlbum()
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "album $id not written" }
                _events.send(PhotoGalleryEvent.AlbumWriteFailed)
            }
        }
    }

    // The selection goes as the action starts; it comes back if the request doesn't get through.
    private fun takeSelection(): Set<Uuid>? {
        val ids = _uiState.value.selected
        if (ids.isEmpty()) return null
        _uiState.update { it.copy(selected = emptySet()) }
        return ids
    }

    // A tagged gallery's photos are in the library or the archive: each moves from where it is.
    private fun moveTo(ids: Set<Uuid>, to: PhotoShelf, restoreSelection: Boolean = false) =
        runMove(moveAction(shelf, to), ids, restoreSelection, undo = { PhotoGalleryUiAction.PutBack(it.moved) }) {
            move(it, shelf?.let(::listOf) ?: listOf(PhotoShelf.Library, PhotoShelf.Archive), to)
        }

    private fun setTag(tag: Uuid, on: Boolean, ids: Set<Uuid>, restoreSelection: Boolean, undoable: Boolean) {
        // The server answers done for a photo already as asked; Undo mustn't take those back.
        val already = _uiState.value.loaded.values.flatMapTo(HashSet()) { items -> items.filter { it.fileId in ids && (tag in it.tags) == on }.map { it.fileId } }
        val undo = { result: PhotoMoveResult -> (result.written - already).takeIf { it.isNotEmpty() }?.let { PhotoGalleryUiAction.UndoTag(tag, it, !on) } }
        val action = when {
            tag == PhotobaseProtocol.FavoriteTag -> if (on) MoveAction.Favorite else MoveAction.Unfavorite
            on -> MoveAction.AddToAlbum
            else -> MoveAction.RemoveFromAlbum
        }
        runMove(action, ids, restoreSelection, undo.takeIf { undoable }) { tagShown(tag, on, it) }
    }

    // Shown on the server's answer, not when the sync brings the photos back.
    private suspend fun PhotoMover.tagShown(tag: Uuid, on: Boolean, ids: Set<Uuid>): PhotoMoveResult =
        setTag(tag, on, ids).also { result -> markTag(result.written, tag, on) }

    private fun markTag(ids: Set<Uuid>, tag: Uuid, on: Boolean) = _uiState.update { state ->
        state.copy(loaded = state.loaded.mapValues { (_, items) -> items.map { if (it.fileId in ids) it.copy(tags = if (on) it.tags + tag else it.tags - tag) else it } })
    }

    // One at a time, in the order asked: an Undo tapped while another action runs waits for it.
    private fun runMove(
        action: MoveAction,
        ids: Set<Uuid>,
        restoreSelection: Boolean = false,
        undo: ((PhotoMoveResult) -> PhotoGalleryUiAction?)? = null,
        block: suspend PhotoMover.(Set<Uuid>) -> PhotoMoveResult,
    ) = runLocked {
        try {
            val result = mover.block(ids)
            // Said as what moved, which only the server's answer tells: a phone folder's photo or an app's copy.
            val said = result.moved.values.firstOrNull()?.let(::moveActionOf) ?: action
            _events.send(PhotoGalleryEvent.Moved(said, result, result.takeIf { it.written.isNotEmpty() }?.let { undo?.invoke(it) }))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "$action of ${ids.size} photos failed" }
            if (restoreSelection) _uiState.update { if (it.selecting) it else it.copy(selected = ids) }
            _events.send(PhotoGalleryEvent.MoveFailed(action))
        }
    }

    private fun runLocked(block: suspend () -> Unit) {
        pending++
        _uiState.update { it.copy(busy = true) }
        (moveScope ?: viewModelScope).launch(Dispatchers.Main.immediate) {
            try {
                moveLock.withLock { block() }
            } finally {
                pending--
                _uiState.update { it.copy(busy = pending > 0) }
            }
        }
    }

    // A day that's gone goes; one whose photos changed is touched and read again, keeping what it shows until then.
    private fun onLibrary(library: LibraryDays) {
        counted = library
        val gone = _uiState.value.loaded.keys.filter { library.countOf(day = it) == 0 }
        if (gone.isNotEmpty()) _uiState.update { state -> state.copy(loaded = state.loaded - gone.toSet()) }
        // Before the screen has laid out and said what it shows, the top: the gallery opens there.
        val top = if (library.days.isEmpty()) null else if (_uiState.value.newestFirst) library.days.first() else library.days.last()
        window.value = window.value?.let { Window(it.first, it.last) } ?: top?.let { Window(it, it) }
    }

    private suspend fun read(window: Window) {
        var landed = false
        // What onLibrary saw, on this same thread: library.value is set on Main, after it.
        val library = counted ?: return
        val last = library.days.size - 1
        if (last < 0) return
        // Indexes into the index's days, newest first, whichever way the grid runs.
        var from = library.indexAtOrNear(maxOf(window.first, window.last))
        var to = library.indexAtOrNear(minOf(window.first, window.last)).coerceAtLeast(from)
        val centre = library.days[(from + to) / 2]
        // Tinies come in the headers, so reading a little either side paints them before they're scrolled to.
        var newer = 0
        while (from > 0 && newer < MARGIN_PHOTOS) newer += library.counts[--from]
        var older = 0
        while (to < last && older < MARGIN_PHOTOS) older += library.counts[++to]
        val inWindow = (from..to).map { library.days[it] }.toSet()
        val loaded = _uiState.value.loaded
        val wanted = (from..to).filter { library.days[it] !in loaded || library.days[it] in stale }
        // Each unbroken run on its own: one span over a gap would parse the held days in it again.
        for (run in wanted.runs()) {
            val days = run.map { library.days[it] }
            // Before reading, so a change while it reads marks the day again.
            stale -= days.toSet()
            inFlight = days.toSet()
            val read = try {
                source.photosOnDays(days.last(), days.first())
            } catch (e: CancellationException) {
                stale += days
                throw e
            } catch (e: Exception) {
                // The placeholders stay until the next scroll, change or Refresh: nothing polls.
                stale += days
                Logger.w(tag = TAG, throwable = e) { "couldn't read the photos of days ${days.last()}..${days.first()}" }
                continue
            } finally {
                inFlight = emptySet()
            }
            val now = counted ?: library
            val arriving = days.filter { now.countOf(it) > 0 }.associateWith { read[it].orEmpty() }
            val ids = arriving.values.flatten().mapTo(HashSet()) { it.fileId }
            landed = true
            _uiState.update { state ->
                // A photo that moved day is held once, on the day it was read on.
                val elsewhere = state.loaded.filterKeys { it !in arriving }.mapValues { (_, items) -> items.filterNot { it.fileId in ids } }
                state.copy(loaded = (elsewhere + arriving).evictedAround(centre, inWindow))
            }
        }
        if (!landed) return
        if (!firstDaysLogged) {
            firstDaysLogged = true
            Logger.i(tag = TAG) { "first days ready ${opened.elapsedNow()} after opening" }
        }
    }

    // A file that arrived replaces its old self wherever it's held, and lands on its day unless it was deleted.
    private fun merge(day: Int, files: List<HomebaseFile>) {
        // A file can arrive twice between counts; its last version is the one that stands.
        val latest = files.associateBy { it.fileId }.values
        val ids = latest.mapTo(HashSet()) { it.fileId }
        val arrived = latest.filter(gallery::holds).mapNotNull { it.toGalleryItem() }
        _uiState.update { state ->
            val without = state.loaded.mapValues { (_, items) -> items.filterNot { it.fileId in ids } }
            val onDay = without[day] ?: return@update state
            // Arrivals first: on a tie the stable sort keeps them on top, as the reads' rowId DESC does.
            state.copy(loaded = without + (day to (arrived + onDay).sortedByDescending(gallery.placedBy::of)))
        }
    }

    // The days farthest from where the screen is go first; the window's days and the open photo's day stay, however
    // many photos they hold.
    private fun Map<Int, List<PhotoGalleryItem>>.evictedAround(centre: Int, window: Set<Int>): Map<Int, List<PhotoGalleryItem>> {
        var held = values.sumOf { it.size }
        if (held <= MAX_HELD_PHOTOS) return this
        val open = _uiState.value.openedFileId
        val kept = toMutableMap()
        for (day in keys.sortedByDescending { abs(it - centre) }) {
            if (held <= MAX_HELD_PHOTOS) break
            if (day in window) continue
            val items = kept.getValue(day)
            if (open != null && items.any { it.fileId == open }) continue
            kept.remove(day)
            held -= items.size
        }
        return kept
    }

    private fun logThumbnailShown() {
        thumbnailsShown++
        if (thumbnailsShown == 1 || thumbnailsShown == FIRST_SCREEN_THUMBNAILS) {
            Logger.i(tag = TAG) { "thumbnail $thumbnailsShown shown ${opened.elapsedNow()} after opening" }
        }
    }

    private companion object {
        // The view model is made when the gallery opens, so counting starts then, not a frame later when the screen
        // first collects; after that, WhileSubscribed's 5 s.
        val FromOpeningWhileShown = SharingStarted { subscribers ->
            SharingStarted.WhileSubscribed(5_000).command(subscribers).onStart { emit(SharingCommand.START) }
        }

        const val TAG = "PhotoGalleryViewModel"
        const val FIRST_SCREEN_THUMBNAILS = 12
        // About two phone screens each way.
        const val MARGIN_PHOTOS = 80
        // A few dozen screens: parsing them again costs more than holding them.
        const val MAX_HELD_PHOTOS = 1_000
        // Parsed in about 50 ms on a Pixel 5; a bigger day takes in arriving photos one by one.
        const val READ_WHOLE_DAY_UP_TO = 150
    }
}

private fun moveAction(from: PhotoShelf?, to: PhotoShelf?): MoveAction = when {
    to == PhotoShelf.Bin -> MoveAction.MoveToBin
    from == PhotoShelf.Bin -> MoveAction.Restore
    to == PhotoShelf.Archive -> MoveAction.Archive
    else -> MoveAction.Unarchive
}

private fun moveActionOf(move: StatusMove): MoveAction {
    val from = PhotoShelf.of(move.from)
    val to = PhotoShelf.of(move.to)
    if (from != to) return moveAction(from, to)
    return when (PhotoBand.of(move.to)) {
        PhotoBand.Own -> if (PhotoBand.of(move.from) == PhotoBand.PhoneFolder) MoveAction.ToTimeline else MoveAction.AddToLibrary
        PhotoBand.PhoneFolder -> MoveAction.BackToPhoneFolder
        else -> MoveAction.OutOfLibrary
    }
}

internal fun PhotoGalleryItem.toViewer(): FullScreenOverlay =
    if (payload.isVideo()) {
        player(shown)
    } else {
        FullScreenOverlay.ViewMessageData(
            messageId = fileId,
            // No name: the viewer titles a photo with its day and time.
            title = "",
            userDate = Instant.fromEpochMilliseconds(capturedAtMs),
            content = "",
            fileId = fileId,
            driveId = driveId,
            payloads = listOf(payload),
            keyHeader = keyHeader,
            selectedPayloadKey = payload.key,
            motionClips = motion?.let { mapOf(payload.key to it) }.orEmpty(),
        )
    }

private fun PhotoGalleryItem.player(video: PayloadDescriptor) = FullScreenOverlay.VideoPlayerData(
    fileId = fileId,
    driveId = driveId,
    payloadKey = video.key,
    keyHeader = video.keyHeaderIn(keyHeader),
    payload = video,
    userDate = Instant.fromEpochMilliseconds(capturedAtMs),
)

// The day's index, or where it would be: the days are newest first.
private fun LibraryDays.indexAtOrNear(day: Int): Int {
    val at = days.asList().binarySearch { day.compareTo(it) }
    return (if (at >= 0) at else -at - 1).coerceIn(0, days.size - 1)
}

private fun List<Int>.runs(): List<IntRange> {
    val runs = mutableListOf<IntRange>()
    var start = firstOrNull() ?: return runs
    for (i in 1..size) {
        if (i == size || this[i] != this[i - 1] + 1) {
            runs += start..this[i - 1]
            if (i < size) start = this[i]
        }
    }
    return runs
}
