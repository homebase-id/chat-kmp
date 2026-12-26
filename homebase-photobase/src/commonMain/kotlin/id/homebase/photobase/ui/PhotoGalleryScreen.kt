package id.homebase.photobase.ui

import id.homebase.api.sync.FirstSync
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.core.util.failureText
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.chat.widget.MomentShareHost
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Shadow
import id.homebase.core.util.formatHms
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import co.touchlab.kermit.Logger
import id.homebase.chat.widget.ViewerAction
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.showSaveFailed
import id.homebase.core.widget.PageArrow
import id.homebase.core.widget.adaptiveSheetIsWide
import id.homebase.photobase.info.PhotoInfoPanel
import id.homebase.photobase.info.PhotoInfoSource
import id.homebase.resources.error_unknown
import id.homebase.resources.media_carousel_next
import id.homebase.resources.media_carousel_previous
import id.homebase.resources.photobase_action_add_to
import id.homebase.resources.photobase_add_to_library
import id.homebase.resources.photobase_bin_title
import id.homebase.resources.photobase_gallery_backup_paused_permissions
import id.homebase.resources.photobase_moment_action
import id.homebase.resources.photobase_share_menu_failed
import id.homebase.resources.photobase_share_preparing
import id.homebase.resources.photobase_save_saving
import id.homebase.resources.share
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.MoveUp
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import id.homebase.common.widget.FileDropZone
import id.homebase.photobase.backup.FolderImport
import id.homebase.photobase.backup.PhotoDrops
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.KeyHeader
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.FullScreenMediaBars
import id.homebase.chat.widget.FullScreenMediaViewer
import id.homebase.chat.widget.FullScreenVideoPlayer
import id.homebase.chat.widget.ViewerMenuItem
import id.homebase.chat.widget.video.VideoPlayDisc
import id.homebase.chat.widget.video.VideoPreloadEffect
import id.homebase.chat.widget.video.playsMotionClips
import id.homebase.chat.widget.video.platformVideoControlsStyle
import id.homebase.chat.widget.video.toVideoData
import id.homebase.core.haptics.HapticEvent
import id.homebase.core.haptics.Haptics
import id.homebase.core.haptics.rememberHaptics
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.forGridTile
import id.homebase.core.image.mediaSharedKey
import id.homebase.core.ui.ViewerHost
import id.homebase.core.ui.ViewerPresence
import id.homebase.core.media.subsample.FlightEnd
import id.homebase.core.media.subsample.FlightStandIn
import id.homebase.core.media.subsample.landed
import id.homebase.chat.widget.viewerBackdropColor
import id.homebase.core.media.MediaPager
import id.homebase.core.media.isPlainKeyDown
import id.homebase.core.media.pagerArrowKeys
import id.homebase.core.media.rememberQueuedPageFling
import id.homebase.core.util.formatMomentDate
import id.homebase.api.client.drives.files.uprightAspect
import id.homebase.core.widget.AdaptiveSheetEdge
import id.homebase.core.widget.ConfirmDialog
import id.homebase.core.widget.NameDialog
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.SelectionTopBar
import id.homebase.photobase.gallery.GalleryLayout
import id.homebase.photobase.gallery.GalleryLines
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.PhotoShelf
import id.homebase.photobase.info.PhotoInfoComments
import id.homebase.photobase.info.PhotoInfoSheet
import id.homebase.resources.MR
import id.homebase.resources.menu_back
import id.homebase.resources.photobase_album_delete
import id.homebase.resources.photobase_album_delete_confirm_text
import id.homebase.resources.photobase_album_delete_confirm_title
import id.homebase.resources.photobase_album_name
import id.homebase.resources.photobase_album_rename
import id.homebase.resources.photobase_albums_title
import id.homebase.resources.photobase_bin_cant_undo
import id.homebase.resources.photobase_bin_delete_confirm_title
import id.homebase.resources.photobase_bin_delete_forever
import id.homebase.resources.photobase_bin_empty
import id.homebase.resources.photobase_bin_empty_confirm_title
import id.homebase.resources.photobase_bin_move
import id.homebase.resources.photobase_bin_move_confirm_text
import id.homebase.resources.photobase_bin_move_confirm_title
import id.homebase.resources.photobase_favorite_state
import id.homebase.resources.photobase_gallery_load_failed
import id.homebase.resources.photobase_gallery_photo
import id.homebase.resources.photobase_gallery_refresh
import id.homebase.resources.photobase_import_folder
import id.homebase.resources.photobase_gallery_retry
import id.homebase.resources.photobase_gallery_sort_newest
import id.homebase.resources.photobase_gallery_sort_oldest
import id.homebase.resources.photobase_gallery_syncing
import id.homebase.resources.photobase_gallery_video
import id.homebase.resources.photobase_info_open
import id.homebase.resources.photobase_info_replay
import id.homebase.resources.photobase_label
import id.homebase.resources.photobase_selection_day
import id.homebase.resources.photobase_selection_day_clear
import id.homebase.resources.photobase_selection_select
import id.homebase.resources.save
import id.homebase.resources.settings
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.io.files.Path
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Thumbnails wait for scrolling to settle; the headers, which carry the tinies, only for a brief pause.
private const val SETTLE_MILLIS = 150L
private val TILE_MIN = 96.dp
private val GRID_GAP = 2.dp
private val GRID_PADDING = 4.dp
private const val HEADERS_AFTER_MILLIS = 60L
private val TOOLBAR_ROOM = 80.dp
private const val SELECTED_SCALE = 0.86f

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PhotoGalleryScreen(
    viewModel: PhotoGalleryViewModel,
    onOpenSettings: (() -> Unit)?,
    backupIndicator: @Composable () -> Unit,
    onOpenLibrary: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    haptics: Haptics = rememberHaptics(),
    drops: PhotoDrops? = null,
    folderImport: FolderImport? = null,
    backupPausedForPermissions: Boolean = false,
    momentShare: MomentShareViewModel? = null,
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle()
    val uiState by state
    val library by viewModel.library.collectAsStateWithLifecycle()
    val moments = momentShare?.takeIf { viewModel.canShareAsMoment }
    val shareAsMoment: (() -> Unit)? = moments?.let { share -> { viewModel.selectionForMoment()?.let(share::open) } }
    val shareOneAsMoment: ((PhotoGalleryItem) -> Unit)? = moments?.let { share -> { item -> viewModel.itemForMoment(item)?.let(share::open) } }
    val loaded = remember(state) { derivedStateOf { state.value.loaded } }
    val selected = remember(state) { derivedStateOf { state.value.selected } }
    // Only the read days that show another number than counted move the grid; other reads fill tiles in place.
    val shown by remember(library) {
        derivedStateOf {
            val counts = library ?: return@derivedStateOf emptyMap()
            loaded.value.filter { (day, items) -> items.size != counts.countOf(day) }.mapValues { it.value.size }
        }
    }
    val layout = remember(library, uiState.newestFirst, shown) { library?.let { GalleryLayout(it, uiState.newestFirst, shown) } }
    val gridState = rememberLazyListState()
    val columns = rememberSaveable { mutableIntStateOf(0) }
    val memory = remember(gridState) { GridMemory(gridState, columns) }
    val onAction: (PhotoGalleryUiAction) -> Unit = remember(viewModel) {
        { action ->
            if (action is PhotoGalleryUiAction.CloseViewer) memory.returnTo = viewModel.uiState.value.openedFileId
            viewModel.onAction(action)
        }
    }
    val gallery = viewModel.gallery
    val snackbar = remember { SnackbarHostState() }
    val files = getUriHandler()
    val shareScope = rememberCoroutineScope()
    val leave by rememberUpdatedState(onBack)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only while the screen is visible: a share menu opened from the background is refused, and the event would be lost.
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { event ->
            when (event) {
                PhotoGalleryEvent.AlbumDeleted -> leave?.invoke()
                is PhotoGalleryEvent.ShareReady -> files.shareFile(Path(event.path)) { e ->
                    shareScope.launch {
                        snackbar.showSnackbar(getString(MR.string.photobase_share_menu_failed, e.message ?: getString(MR.string.error_unknown)))
                    }
                }
                is PhotoGalleryEvent.SaveRefused -> files.offerRefused(event.refused) { e -> shareScope.launch { snackbar.showSaveFailed(e.failureText()) } }
                    else -> snackbar.show(event, onAction)
                }
            }
        }
    }
    // Saved, so coming back to the gallery doesn't say it again during the same pause.
    var pauseNoticeShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(backupPausedForPermissions) {
        if (!backupPausedForPermissions) {
            pauseNoticeShown = false
        } else if (!pauseNoticeShown) {
            pauseNoticeShown = true
            snackbar.showSnackbar(getString(MR.string.photobase_gallery_backup_paused_permissions))
        }
    }
    val dropOutcome = drops?.outcome?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(dropOutcome) {
        if (drops != null && dropOutcome != null) {
            snackbar.show(dropOutcome)
            drops.outcomeShown(dropOutcome)
        }
    }
    val dropProgress = drops?.progress?.collectAsStateWithLifecycle()
    val importFolder = rememberFolderImport(folderImport, snackbar)
    // Read in derivedStateOf and the card alone, so each upload's verdict doesn't recompose the gallery.
    val dropGoing by remember(dropProgress) { derivedStateOf { dropProgress?.value != null } }
    var picking by remember { mutableStateOf<AlbumPick?>(null) }
    var naming by remember { mutableStateOf<AlbumNaming?>(null) }
    val albumName = viewModel.albumName.collectAsStateWithLifecycle().value
    val title = albumName ?: stringResource(gallery.look.title)
    picking?.let { pick ->
        AlbumPickerSheet(
            albums = viewModel.albums,
            leaveOut = (gallery as? PhotoGallery.Album)?.id,
            onPick = { picking = null; onAction(PhotoGalleryUiAction.AddSelectedToAlbum(it, pick.fileId)) },
            onNew = { picking = null; naming = AlbumNaming.New(pick.fileId) },
            onDismiss = { picking = null },
        )
    }
    uiState.shareOffer?.let { item ->
        PhotoShareSheet(item, onShare = { onAction(PhotoGalleryUiAction.ShareAs(it)) }, onDismiss = { onAction(PhotoGalleryUiAction.DismissShare) })
    }
    momentShare?.let { MomentShareHost(it, snackbar, onShared = { onAction(PhotoGalleryUiAction.ClearSelection) }) }
    when (val name = naming) {
        is AlbumNaming.New -> NewAlbumDialog(
            onCreate = { naming = null; onAction(PhotoGalleryUiAction.AddSelectedToNewAlbum(it, name.fileId)) },
            onDismiss = { naming = null },
        )
        AlbumNaming.Rename -> NameDialog(
            title = stringResource(MR.string.photobase_album_rename),
            label = stringResource(MR.string.photobase_album_name),
            confirmLabel = stringResource(MR.string.save),
            initial = albumName.orEmpty(),
            onConfirm = { naming = null; onAction(PhotoGalleryUiAction.RenameAlbum(it)) },
            onDismiss = { naming = null },
        )
        null -> Unit
    }
    // Moving to the bin asks first: a missed tap on a small phone mustn't take photos away unnoticed.
    var asking by remember { mutableStateOf<PhotoGalleryUiAction?>(null) }
    // The viewer's question goes with its photo, should a sync take that away.
    LaunchedEffect(uiState.openedFileId) {
        val pending = asking as? PhotoGalleryUiAction.MovePhotoToBin
        if (pending != null && pending.fileId != uiState.openedFileId) asking = null
    }
    asking?.let { action ->
        val selected = uiState.selected.size
        val toBin = when (action) {
            is PhotoGalleryUiAction.MovePhotoToBin -> 1
            is PhotoGalleryUiAction.MoveSelected -> selected.takeIf { action.to == PhotoShelf.Bin }
            else -> null
        }
        val question = when {
            toBin != null -> Triple(
                pluralStringResource(MR.plurals.photobase_bin_move_confirm_title, toBin, toBin),
                pluralStringResource(MR.plurals.photobase_bin_move_confirm_text, toBin),
                stringResource(MR.string.photobase_bin_move),
            )
            action == PhotoGalleryUiAction.DeleteForGood -> Triple(
                pluralStringResource(MR.plurals.photobase_bin_delete_confirm_title, selected, selected),
                pluralStringResource(MR.plurals.photobase_bin_cant_undo, selected),
                stringResource(MR.string.photobase_bin_delete_forever),
            )
            action == PhotoGalleryUiAction.DeleteAlbum -> Triple(
                stringResource(MR.string.photobase_album_delete_confirm_title, title),
                stringResource(MR.string.photobase_album_delete_confirm_text),
                stringResource(MR.string.photobase_album_delete),
            )
            action == PhotoGalleryUiAction.EmptyBin -> Triple(
                stringResource(MR.string.photobase_bin_empty_confirm_title),
                pluralStringResource(MR.plurals.photobase_bin_cant_undo, layout?.photoCount ?: 0),
                stringResource(MR.string.photobase_bin_empty),
            )
            else -> null
        }
        question?.let { (title, text, confirmLabel) ->
            ConfirmDialog(
                title = title,
                text = text,
                confirmLabel = confirmLabel,
                destructive = true,
                onConfirm = {
                    asking = null
                    onAction(action)
                },
                onDismiss = { asking = null },
            )
        }
    }
    var infoOn by remember { mutableStateOf<PhotoGalleryItem?>(null) }
    val infoEdge = remember { AdaptiveSheetEdge() }
    var motionReplay by remember { mutableIntStateOf(0) }
    val wide = adaptiveSheetIsWide()
    // A sheet goes with its photo, or it opens again over the next one viewed; a docked panel shows whichever photo is shown.
    LaunchedEffect(uiState.openedFileId, wide) {
        if (!wide || uiState.openedFileId == null) infoOn = null
    }
    val source = viewModel.photoInfo
    // The gallery's newest copy, kept once seen, so the sheet follows a sync of its own edits wherever the photo goes.
    val newest by remember(infoOn?.fileId) {
        derivedStateOf { infoOn?.let { shown -> loaded.value.itemOf(shown.fileId) } }
    }
    LaunchedEffect(newest) { newest?.let { infoOn = it } }
    val item = infoOn
    if (!wide && item != null && source != null && item.fileId == uiState.openedFileId) {
        GalleryPhotoInfo(item, docked = false, viewModel, source, gallery, uiState.deletingComments, onAction, onClose = { infoOn = null }, infoEdge)
    }
    FileDropZone(
        enabled = drops?.isSupported == true && !dropGoing,
        wording = PhotoDropWording,
        onFilesDropped = { drops?.drop(it) },
        modifier = Modifier.fillMaxSize(),
        acceptFolders = true,
    ) {
        ViewerHost(
            open = layout?.takeIf { uiState.openedFileId != null },
            onClose = { onAction(PhotoGalleryUiAction.CloseViewer) },
            modifier = Modifier.fillMaxSize(),
            viewer = { shownLayout, sharedTransitionScope, animatedVisibilityScope ->
                val moveToBin = { fileId: Uuid -> asking = PhotoGalleryUiAction.MovePhotoToBin(fileId) }.takeIf { gallery.shelf != PhotoShelf.Bin }
                GalleryViewer(
                    // The live id: null while closing.
                    uiState.openedFileId, shownLayout, loaded.value, onAction, moveToBin,
                    // A tap waits for the one before it, so a second can't send the same again.
                    photoActions = if (gallery == PhotoGallery.Bin) null else !uiState.busy,
                    onAddToAlbum = { picking = AlbumPick(it) },
                    onInfo = { item: PhotoGalleryItem -> infoOn = item }.takeIf { source != null },
                    infoEdge = infoEdge,
                    infoShown = { infoOn != null },
                    wide = wide,
                    infoPanel = source?.takeIf { wide }?.let { source ->
                        { shown -> GalleryPhotoInfo(shown, docked = true, viewModel, source, gallery, uiState.deletingComments, onAction, onClose = { infoOn = null }, infoEdge) }
                    },
                    onCloseInfo = { infoOn = null },
                    motionReplay = motionReplay,
                    onReplay = { motionReplay += 1 },
                    onUnreadPage = { memory.returnToSlot = it },
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    sharing = uiState.sharing,
                    onShare = { item: PhotoGalleryItem -> onAction(PhotoGalleryUiAction.Share(item)) }.takeIf { viewModel.canShare && files.sharesFiles },
                    saving = uiState.saving,
                    onSave = { item: PhotoGalleryItem -> onAction(PhotoGalleryUiAction.Save(item)) }.takeIf { viewModel.canSave },
                    onShareAsMoment = shareOneAsMoment,
                )
            },
        ) { sharedTransitionScope, animatedVisibilityScope ->
            GalleryGrid(
                uiState, gallery, title, layout, loaded, selected, onAction, onOpenSettings, backupIndicator, onOpenLibrary, onBack,
                { asking = it }, { picking = AlbumPick(null) }, { naming = AlbumNaming.Rename }.takeIf { gallery is PhotoGallery.Album && albumName != null }, memory, haptics, sharedTransitionScope, animatedVisibilityScope,
                onShareAsMoment = shareAsMoment,
                onImportFolder = importFolder,
            )
        }
        // Above the selection's toolbar when a failed action gives the selection back.
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = if (uiState.selecting) TOOLBAR_ROOM else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SnackbarHost(snackbar)
            if (dropGoing && dropProgress != null) PhotoDropProgressCard({ dropProgress.value }, Modifier.padding(16.dp))
            FolderImportProgressCard(folderImport, Modifier.padding(16.dp))
        }
    }
}

private fun Map<Int, List<PhotoGalleryItem>>.itemOf(fileId: Uuid): PhotoGalleryItem? =
    values.firstNotNullOfOrNull { day -> day.firstOrNull { it.fileId == fileId } }

/** Info on [item], [docked] beside the viewer or in a sheet; it takes comments once the server has it: they point at its globalTransitId. */
@Composable
private fun GalleryPhotoInfo(
    item: PhotoGalleryItem,
    docked: Boolean,
    viewModel: PhotoGalleryViewModel,
    source: PhotoInfoSource,
    gallery: PhotoGallery,
    deletingComments: Set<Uuid>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    onClose: () -> Unit,
    edge: AdaptiveSheetEdge,
) {
    val albumList by viewModel.albums.collectAsStateWithLifecycle()
    val albums = remember(albumList, item) { albumList.orEmpty().filter { it.id in item.tags }.map { it.name } }
    val inBin = gallery == PhotoGallery.Bin
    // Per photo, so a docked panel's half-typed comment waits on its photo while the user pages on.
    val drafts = remember { mutableMapOf<Uuid, PhotoCommentDraft>() }
    val comments = item.uniqueId?.takeIf { item.globalTransitId != null && viewModel.canComment && !inBin }?.let { photoId ->
        val draft = drafts.getOrPut(photoId) { PhotoCommentDraft() }
        PhotoInfoComments(
            thread = {
                PhotoComments(
                    photoId = photoId,
                    comments = remember(photoId) { viewModel.commentsOf(photoId) },
                    photoReactions = remember(photoId) { viewModel.reactionsOf(photoId) },
                    commentReactionsOf = viewModel::reactionsOf,
                    draft = draft,
                    deleting = deletingComments,
                    onAction = onAction,
                )
            },
            field = { expandSheet -> PhotoCommentField(photoId, draft, onAction, expandSheet) },
        )
    }
    if (docked) {
        PhotoInfoPanel(item, source, albums, backedUp = !inBin, editable = !inBin, onClose = onClose, comments = comments)
    } else {
        PhotoInfoSheet(item, source, albums, backedUp = !inBin, editable = !inBin, onDismiss = onClose, edge = edge, comments = comments)
    }
}

/** Outlives the grid while the viewer covers it. */
/** [columns] is the column count [state]'s index was taken in, saved with it. */
internal class GridMemory(val state: LazyListState, val columns: MutableIntState = mutableIntStateOf(0)) {
    var newestFirst: Boolean? = null
    var topDay: Int? = null
    var returnTo: Uuid? = null
    // The viewer's day and slot when that day wasn't read yet: the open photo is still the one before it.
    var returnToSlot: Pair<Int, Int>? = null
}

/** Every photo of the library in the grid's order, one per page; a page whose day isn't read yet reads it. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryViewer(
    openedFileId: Uuid?,
    layout: GalleryLayout,
    loaded: Map<Int, List<PhotoGalleryItem>>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    onMoveToBin: ((Uuid) -> Unit)?,
    /** Whether the heart, Add to and Bin are enabled; null shows none of them. */
    photoActions: Boolean?,
    onAddToAlbum: (Uuid) -> Unit,
    onInfo: ((PhotoGalleryItem) -> Unit)?,
    infoEdge: AdaptiveSheetEdge,
    infoShown: () -> Boolean,
    /** A wide window: arrows at the photo's sides, and Info as [infoPanel] instead of a sheet. */
    wide: Boolean,
    /** Info docked at the end, for the photo shown; null without it. */
    infoPanel: (@Composable (PhotoGalleryItem) -> Unit)?,
    onCloseInfo: () -> Unit,
    motionReplay: Int,
    onReplay: () -> Unit,
    onUnreadPage: (Pair<Int, Int>?) -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    sharing: Uuid? = null,
    onShare: ((PhotoGalleryItem) -> Unit)? = null,
    saving: Uuid? = null,
    onSave: ((PhotoGalleryItem) -> Unit)? = null,
    onShareAsMoment: ((PhotoGalleryItem) -> Unit)? = null,
) {
    val opened by rememberUpdatedState(openedFileId)
    val initialPage = remember { openedFileId?.let { layout.photoOf(it, loaded) } ?: 0 }
    val pagerState = rememberPagerState(initialPage) { layout.photoCount }
    val close = { onAction(PhotoGalleryUiAction.CloseViewer) }
    val showUI = remember { mutableStateOf(true) }
    val keys = remember { FocusRequester() }
    // Over the viewer and its panel: the panel's comment field keeps the keys while it's typed in.
    val hasKeys = remember { mutableStateOf(false) }
    // A page's focused content can leave (a video becomes its still), which clears focus altogether.
    LaunchedEffect(keys) { snapshotFlow { hasKeys.value }.collect { if (!it) keys.requestFocus() } }
    // The day and slot of a page whose day is still being read: when it arrives, that photo becomes the open one.
    val awaiting = remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(layout, loaded) {
        if (layout.photoCount == 0) {
            close()
            return@LaunchedEffect
        }
        val waitingOn = awaiting.value
        if (waitingOn != null) {
            // Photos arriving before it move its page; a day that's gone takes the viewer with it.
            val at = layout.photoOf(waitingOn.first, waitingOn.second)
            if (at == null) {
                close()
                return@LaunchedEffect
            }
            if (at != pagerState.settledPage) repin(pagerState, at, "awaited day")
        } else {
            // Photos arriving above the open one would otherwise leave the pager on a different photo.
            // Against the settled page, not the current one: mid-swipe, current is already the neighbour.
            val at = opened?.let { layout.photoOf(it, loaded) }
            if (at == null) {
                close()
                return@LaunchedEffect
            }
            if (at != pagerState.settledPage) repin(pagerState, at, "open photo")
        }
        snapshotFlow { pagerState.settledPage }.collect { page ->
            Logger.i(tag = VIEWER_LOG) { "settled on page $page" }
            val place = layout.locate(page)
            onAction(PhotoGalleryUiAction.Showing(place.first, place.first))
            val item = layout.photoAt(page, loaded)
            awaiting.value = if (item == null) place else null
            onUnreadPage(awaiting.value)
            if (item != null && item.fileId != opened) onAction(PhotoGalleryUiAction.Open(item))
        }
    }
    val shown = layout.photoAt(pagerState.settledPage, loaded)
    val aboveSheet = remember(infoEdge) { PhotoAboveSheet(infoEdge) }
    val settle = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val scope = rememberCoroutineScope()
    val barInsets = TopAppBarDefaults.windowInsets
    val barsHeight: Density.() -> Float = { barInsets.getTop(this) + if (showUI.value) TopAppBarDefaults.TopAppBarExpandedHeight.toPx() else 0f }
    var zoomed by remember { mutableStateOf(false) }
    val flying = !animatedVisibilityScope.transition.landed
    // Taken at each flight's start: a zoomed, lifted or mid-swipe photo isn't where a flight would start, so it fades.
    val flies = remember(flying) { !zoomed && !infoShown() && !pagerState.isScrollInProgress }
    val pageFling = rememberQueuedPageFling(pagerState)
    val panelOpen = infoPanel != null && infoShown()
    // After the host's: back, and Esc on desktop, close the panel before the viewer.
    ScreenBackHandler(enabled = panelOpen, onBack = onCloseInfo)
    val toggleInfo = onInfo?.let { open -> { item: PhotoGalleryItem -> if (infoShown()) onCloseInfo() else open(item) } }
    val pointerMoves = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    var arrowsShown by remember { mutableStateOf(false) }
    val panelHasFocus = remember { mutableStateOf(false) }
    // A page whose day is still being read has no photo: the panel stays on the one before.
    var lastShown by remember { mutableStateOf(shown) }
    SideEffect { if (shown != null) lastShown = shown }
    LaunchedEffect(pointerMoves) {
        pointerMoves.collectLatest {
            arrowsShown = true
            delay(ARROWS_IDLE_MS)
            arrowsShown = false
        }
    }
    // Over the panel too, whose buttons can take the focus: its text fields use the arrows themselves.
    Row(Modifier.fillMaxSize().onFocusChanged { hasKeys.value = it.hasFocus }.pagerArrowKeys(pagerState)) {
        Box(
            Modifier.weight(1f).fillMaxHeight().testTag(VIEWER_PHOTOS_TAG).then(if (!wide) Modifier else Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    // A relayout's synthetic move stays put: without this the arrows' own fade would bring them back.
                    var lastAt: Offset? = null
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val mouse = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
                        // A click counts too: one resting on an arrow keeps it there.
                        val active = event.type == PointerEventType.Press || event.type == PointerEventType.Release || mouse.position != lastAt
                        if (event.type != PointerEventType.Exit && active) pointerMoves.tryEmit(Unit)
                        lastAt = mouse.position
                        // A click on the photo takes the keys back from the panel.
                        if (event.type == PointerEventType.Press && panelHasFocus.value) keys.requestFocus()
                    }
                }
            }),
        ) {
            MediaPager(
                pageCount = layout.photoCount,
                state = pagerState,
                flingBehavior = pageFling,
                key = { page -> layout.photoAt(page, loaded)?.fileId?.toString() ?: "slot-$page" },
                modifier = Modifier.fillMaxSize().onKeyEvent { event ->
                    // On the photo alone: a text field types a letter on its typed event, so its key-down would bubble.
                    if (!event.isPlainKeyDown() || event.key != Key.I || flying) return@onKeyEvent false
                    val item = shown ?: lastShown.takeIf { infoPanel != null } ?: return@onKeyEvent false
                    toggleInfo?.invoke(item) != null
                }.focusRequester(keys).focusable()
                    .swipeUpForInfo(
                        aboveSheet.lift,
                        pagerState,
                        pageFling,
                        canStart = {
                            shown != null && onInfo != null && !zoomed && !pagerState.isScrollInProgress && !flying
                        },
                        onSwipeUp = { upward ->
                            shown?.let { onInfo?.invoke(it) }
                            // A docked panel has no edge to hand the photo over to.
                            scope.launch { if (wide) aboveSheet.lift.animateTo(0f, settle) else aboveSheet.handOver(settle, upward, infoShown) }
                        },
                    ),
            ) { page ->
                val item = layout.photoAt(page, loaded)
                if (item == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    return@MediaPager
                }
                // And the open photo: when photos change places, the settled page briefly shows another, whose focus would scroll back to it.
                val settled = page == pagerState.settledPage && item.fileId == openedFileId
                val pageFlies = page == pagerState.settledPage && flies
                when (val viewer = remember(item) { item.toViewer() }) {
                    is FullScreenOverlay.ViewMessageData -> FullScreenMediaViewer(
                        mediaModifier = with(aboveSheet) { Modifier.fitAbove(item.payload.uprightAspect().takeUnless { zoomed }, barsHeight) },
                        data = viewer,
                        onDismiss = close,
                        // By page, not the opened id: a close clears that as it starts.
                        sharedTransitionScope = sharedTransitionScope.takeIf { pageFlies },
                        animatedVisibilityScope = animatedVisibilityScope.takeIf { pageFlies },
                        uncropsTile = true,
                        insidePager = true,
                        showUIState = showUI,
                        // A native video view can't follow the open and close flight, so a Live photo's clip waits for it to end.
                        isFocused = settled && !flying,
                        motionReplay = if (settled) motionReplay else 0,
                        onZoomedChanged = if (page == pagerState.settledPage) { isZoomed -> zoomed = isZoomed } else null,
                        barsHeld = flying,
                        drawsBars = false,
                    )
                    // A player plays as soon as it's composed, so a neighbour shows its still until swiped to.
                    // The open video caches itself as it plays; preloading it too would download it twice.
                    is FullScreenOverlay.VideoPlayerData -> {
                        // A video opens with its chrome hidden, on black: what stands in its place in a flight must match.
                        // Shown from the start on web only, as the player's own default.
                        val chrome = remember(item) { mutableStateOf(platformVideoControlsStyle == null) }
                        if (flying) {
                            ViewerPresence.Hold()
                            Box(Modifier.fillMaxSize().background(viewerBackdropColor(chrome.value)))
                        } else if (settled) {
                            // Not moved above the sheet: a native video view can't follow it.
                            FullScreenVideoPlayer(
                                data = viewer,
                                onDismiss = close,
                                extraActions = { FavoriteAction(item, photoActions, onAction) },
                                menuItems = photoMenu(item, toggleInfo, onReplay = null),
                                actions = photoActions(item, photoActions, sharing, onShare, onShareAsMoment, saving, onSave, onAddToAlbum, onMoveToBin) { onAction(PhotoGalleryUiAction.ToTimeline(it)) },
                                showUIState = chrome,
                                poster = { VideoStillImage(item) },
                                titledByDay = true,
                            )
                        } else {
                            VideoPreloadEffect(remember(viewer) { viewer.toVideoData() })
                            VideoStill(item)
                        }
                    }
                    else -> Unit
                }
            }
            // A video's native view can't fly: its still does, always there so a close has bounds to fly from.
            shown?.takeIf { flies && it.payload.isVideo() }?.let { item -> TileStandIn(item, shows = flying, sharedTransitionScope, animatedVisibilityScope) }
            // Over the pager, not on each page: a swipe moves the photo under the bars, not the bars with it. A video's player has its own.
            shown?.let { item ->
                (remember(item) { item.toViewer() } as? FullScreenOverlay.ViewMessageData)?.let { viewer ->
                    FullScreenMediaBars(
                        data = viewer,
                        showUI = showUI.value,
                        waiting = flying,
                        onDismiss = close,
                        extraActions = { FavoriteAction(item, photoActions, onAction) },
                        menuItems = photoMenu(item, toggleInfo, onReplay.takeIf { item.motion != null && playsMotionClips }),
                        actions = photoActions(item, photoActions, sharing, onShare, onShareAsMoment, saving, onSave, onAddToAlbum, onMoveToBin) { onAction(PhotoGalleryUiAction.ToTimeline(it)) },
                        titledByDay = true,
                    )
                }
            }
            PageArrows(pagerState) { wide && arrowsShown && showUI.value && !zoomed && !flying }
        }
        infoPanel?.let { panel ->
            AnimatedVisibility(panelOpen) {
                (shown ?: lastShown)?.let { Box(Modifier.width(INFO_PANEL_WIDTH).onFocusChanged { panelHasFocus.value = it.hasFocus }) { panel(it) } }
            }
        }
    }
}

@Composable
private fun TileStandIn(
    item: PhotoGalleryItem,
    shows: Boolean,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val aspect = item.payload.uprightAspect()
    FlightStandIn(aspect, mediaSharedKey(item.fileId, item.shown.key), sharedTransitionScope, animatedVisibilityScope, shows, FlightEnd.ofViewer(aspect)) {
        // Cropped like the tile in a box of the video's shape, so the square tile uncrops; fitted when the shape isn't known.
        val scale = if (aspect != null) ContentScale.Crop else ContentScale.Fit
        item.rememberTileImageData()?.let { HomebaseImage(it, contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize()) }
    }
}

/** Not focusable: the arrow keys stay with the pager. */
@Composable
private fun PageArrows(pagerState: PagerState, visible: () -> Boolean) {
    val scope = rememberCoroutineScope()
    val turn = { step: Int -> scope.launch { pagerState.animateScrollToPage(pagerState.targetPage + step) } }
    val unfocused = Modifier.focusProperties { canFocus = false }
    AnimatedVisibility(visible(), Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
        Box {
            if (pagerState.targetPage > 0) {
                PageArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(MR.string.media_carousel_previous), unfocused.align(Alignment.CenterStart)) { turn(-1) }
            }
            if (pagerState.targetPage < pagerState.pageCount - 1) {
                PageArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(MR.string.media_carousel_next), unfocused.align(Alignment.CenterEnd)) { turn(1) }
            }
        }
    }
}

private suspend fun repin(pagerState: PagerState, page: Int, why: String) {
    Logger.i(tag = VIEWER_LOG) {
        "re-pinned to page $page for the $why: settled ${pagerState.settledPage}, current ${pagerState.currentPage}, " +
            "scrolling ${pagerState.isScrollInProgress}"
    }
    pagerState.scrollToPage(page)
}

internal const val VIEWER_LOG = "PhotoViewer"
private val INFO_PANEL_WIDTH = 360.dp
private const val ARROWS_IDLE_MS = 2_000L
internal const val VIEWER_PHOTOS_TAG = "gallery-viewer-photos"

@Composable
private fun FavoriteAction(item: PhotoGalleryItem, enabled: Boolean?, onAction: (PhotoGalleryUiAction) -> Unit) {
    if (enabled != null) FavoriteButton(item.favorite, enabled) { onAction(PhotoGalleryUiAction.SetFavorite(!item.favorite, item.fileId)) }
}

@Composable
private fun photoMenu(item: PhotoGalleryItem, onInfo: ((PhotoGalleryItem) -> Unit)?, onReplay: (() -> Unit)?): List<ViewerMenuItem> =
    listOfNotNull(
        onInfo?.let { ViewerMenuItem(stringResource(MR.string.photobase_info_open), Icons.Outlined.Info) { it(item) } },
        onReplay?.let { ViewerMenuItem(stringResource(MR.string.photobase_info_replay), Icons.Outlined.MotionPhotosOn, onClick = it) },
    )

/** [enabled] null leaves out what changes the library; a photo being shared or saved holds every Share or Save back. */
@Composable
internal fun photoActions(
    item: PhotoGalleryItem,
    enabled: Boolean?,
    sharing: Uuid?,
    onShare: ((PhotoGalleryItem) -> Unit)?,
    onShareAsMoment: ((PhotoGalleryItem) -> Unit)?,
    saving: Uuid?,
    onSave: ((PhotoGalleryItem) -> Unit)?,
    onAddToAlbum: (Uuid) -> Unit,
    onMoveToBin: ((Uuid) -> Unit)?,
    onAddToLibrary: (Uuid) -> Unit,
): List<ViewerAction> {
    val busy = stringResource(MR.string.photobase_share_preparing).takeIf { sharing == item.fileId }
    val share = onShare?.let { ViewerAction(stringResource(MR.string.share), Icons.Outlined.Share, sharing == null, busy) { it(item) } }
    val savingLabel = stringResource(MR.string.photobase_save_saving).takeIf { saving == item.fileId }
    val save = onSave?.let { ViewerAction(stringResource(MR.string.save), Icons.Outlined.Download, saving == null, savingLabel) { it(item) } }
    val moment = onShareAsMoment?.let { ViewerAction(stringResource(MR.string.photobase_moment_action), Icons.Outlined.AutoAwesome) { it(item) } }
    if (enabled == null) return listOfNotNull(share, moment, save)
    return listOfNotNull(
        share,
        moment,
        save,
        ViewerAction(stringResource(MR.string.photobase_action_add_to), Icons.Outlined.Add, enabled) { onAddToAlbum(item.fileId) },
        if (item.addableToLibrary) ViewerAction(stringResource(MR.string.photobase_add_to_library), Icons.Outlined.MoveUp, enabled) { onAddToLibrary(item.fileId) } else null,
        onMoveToBin?.let { ViewerAction(stringResource(MR.string.photobase_bin_title), Icons.Outlined.Delete, enabled) { it(item.fileId) } },
    )
}

@Composable
private fun VideoStill(item: PhotoGalleryItem) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        VideoStillImage(item)
        VideoPlayDisc()
    }
}

/** A video page's still: next to the open page, and over the player until its first frame. */
@Composable
private fun VideoStillImage(item: PhotoGalleryItem) {
    remember(item.fileId, item.payload.key) { item.tileImageData() }?.let { imageData ->
        HomebaseImage(
            imageData = imageData,
            contentDescription = stringResource(MR.string.photobase_gallery_video),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** The grid tile's image, also drawn by a video's flight so the two match. */
@Composable
internal fun PhotoGalleryItem.rememberTileImageData(): HomebaseImageData? =
    remember(fileId, payload.key, shown.key) { tileImageData()?.forGridTile() }

internal fun PhotoGalleryItem.tileImageData(): HomebaseImageData? {
    val iv = shown.iv?.bytes ?: return null
    return HomebaseImageData.from(
        driveId = driveId,
        fileId = fileId,
        descriptor = shown,
        previewThumbnail = shown.previewThumbnail?.toEmbeddedThumb(),
        keyHeader = KeyHeader(iv = iv, aesKey = keyHeader.aesKey),
    )
}

@Composable
private fun GalleryGrid(
    uiState: PhotoGalleryUiState,
    gallery: PhotoGallery,
    title: String,
    layout: GalleryLayout?,
    loaded: State<Map<Int, List<PhotoGalleryItem>>>,
    selected: State<Set<Uuid>>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    onOpenSettings: (() -> Unit)?,
    backupIndicator: @Composable () -> Unit,
    onOpenLibrary: (() -> Unit)?,
    onBack: (() -> Unit)?,
    onConfirm: (PhotoGalleryUiAction) -> Unit,
    onAddToAlbum: () -> Unit,
    onRenameAlbum: (() -> Unit)?,
    memory: GridMemory,
    haptics: Haptics,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onShareAsMoment: (() -> Unit)?,
    onImportFolder: ImportFolderAction?,
) {
    val hasPhotos = (layout?.photoCount ?: 0) > 0
    ScreenBackHandler(enabled = uiState.selecting) { onAction(PhotoGalleryUiAction.ClearSelection) }
    Scaffold(
        topBar = {
            when {
                uiState.selecting -> SelectionTopBar(uiState.selected.size, onClear = { onAction(PhotoGalleryUiAction.ClearSelection) })
                gallery == PhotoGallery.Library -> LibraryTopBar(uiState, onAction, onOpenSettings, backupIndicator, onOpenLibrary, onImportFolder)
                else -> TopAppBar(
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                            }
                        }
                    },
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        if (gallery == PhotoGallery.Bin) {
                            TextButton(onClick = { onConfirm(PhotoGalleryUiAction.EmptyBin) }, enabled = hasPhotos && !uiState.busy) {
                                Text(stringResource(MR.string.photobase_bin_empty))
                            }
                        }
                        if (gallery is PhotoGallery.Album) AlbumMenu(enabled = !uiState.busy, onRename = onRenameAlbum, onDelete = { onConfirm(PhotoGalleryUiAction.DeleteAlbum) })
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
        ) {
            when (galleryBody(hasPhotos, counted = layout != null, uiState)) {
                GalleryBody.Photos -> PhotoGrid(checkNotNull(layout), loaded, onAction, memory, sharedTransitionScope, animatedVisibilityScope, haptics, selected)
                GalleryBody.Syncing -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    SyncingLabel(uiState.syncedSoFar ?: 0)
                }
                GalleryBody.SyncFailed -> FirstSyncScreen(uiState.firstSync, MR.string.photobase_label) { onAction(PhotoGalleryUiAction.SyncAgain) }
                GalleryBody.CountFailed -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(MR.string.photobase_gallery_load_failed),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = { onAction(PhotoGalleryUiAction.Retry) }) {
                        Text(stringResource(MR.string.photobase_gallery_retry))
                    }
                }
                GalleryBody.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                GalleryBody.Empty -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = gallery.look.icon,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(gallery.look.emptyText),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Not for a routine round that brings nothing: every reconnect starts one.
            if ((uiState.syncedSoFar ?: 0) > 0 && hasPhotos) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    SyncingLabel(uiState.syncedSoFar ?: 0, Modifier.padding(vertical = 6.dp))
                }
            }
            if (uiState.selecting) {
                SelectionToolbar(
                    gallery = gallery,
                    enabled = !uiState.busy,
                    picked = uiState.picked(),
                    onAction = onAction,
                    onConfirm = onConfirm,
                    onAddToAlbum = onAddToAlbum,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                    onShareAsMoment = onShareAsMoment,
                )
            }
        }
    }
}

internal enum class GalleryBody { Photos, Syncing, SyncFailed, CountFailed, Loading, Empty }

internal fun galleryBody(hasPhotos: Boolean, counted: Boolean, uiState: PhotoGalleryUiState): GalleryBody = when {
    hasPhotos -> GalleryBody.Photos
    // While the drive is still syncing, "nothing backed up" may not be true.
    uiState.isSyncing -> GalleryBody.Syncing
    uiState.firstSync is FirstSync.Failed -> GalleryBody.SyncFailed
    !counted && uiState.countFailed -> GalleryBody.CountFailed
    !counted || !uiState.librarySynced || uiState.firstSync == FirstSync.Running -> GalleryBody.Loading
    else -> GalleryBody.Empty
}

private sealed interface AlbumNaming {
    data class New(val fileId: Uuid?) : AlbumNaming
    data object Rename : AlbumNaming
}

/** [fileId] is the viewer's photo; null adds the selection. */
private data class AlbumPick(val fileId: Uuid?)

// Null onRename: the album's name isn't read yet, and both dialogs name it.
@Composable
private fun AlbumMenu(enabled: Boolean, onRename: (() -> Unit)?, onDelete: () -> Unit) {
    OverflowMenu { item ->
        item(MR.string.photobase_album_rename, Icons.Outlined.Edit, enabled && onRename != null) { onRename?.invoke() }
        item(MR.string.photobase_album_delete, Icons.Outlined.Delete, enabled && onRename != null, onDelete)
    }
}

@Composable
private fun LibraryTopBar(
    uiState: PhotoGalleryUiState,
    onAction: (PhotoGalleryUiAction) -> Unit,
    onOpenSettings: (() -> Unit)?,
    backupIndicator: @Composable () -> Unit,
    onOpenLibrary: (() -> Unit)?,
    onImportFolder: ImportFolderAction?,
) {
    TopAppBar(
        title = { Text(stringResource(MR.string.photobase_label)) },
        actions = {
            if (onOpenLibrary != null) {
                IconButton(onClick = onOpenLibrary) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = stringResource(MR.string.photobase_albums_title))
                }
            }
            backupIndicator()
            IconButton(onClick = { onAction(PhotoGalleryUiAction.ToggleSort) }) {
                Icon(
                    Icons.Outlined.SwapVert,
                    contentDescription = stringResource(
                        if (uiState.newestFirst) MR.string.photobase_gallery_sort_newest else MR.string.photobase_gallery_sort_oldest,
                    ),
                )
            }
            OverflowMenu { item ->
                item(MR.string.photobase_gallery_refresh, Icons.Outlined.Refresh, !uiState.isSyncing) { onAction(PhotoGalleryUiAction.Refresh) }
                if (onImportFolder != null) item(MR.string.photobase_import_folder, Icons.Outlined.DriveFolderUpload, onImportFolder.enabled, onImportFolder.start)
                if (onOpenSettings != null) item(MR.string.settings, Icons.Outlined.Settings, true, onOpenSettings)
            }
        },
    )
}

@Composable
private fun SyncingLabel(syncedSoFar: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(MR.string.photobase_gallery_syncing, syncedSoFar),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
internal fun PhotoGrid(
    layout: GalleryLayout,
    loaded: State<Map<Int, List<PhotoGalleryItem>>>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    memory: GridMemory,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    haptics: Haptics = rememberHaptics(),
    selected: State<Set<Uuid>> = remember { mutableStateOf(emptySet()) },
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = galleryColumns(constraints.maxWidth, LocalDensity.current)
        val lines = remember(layout, columns) { GalleryLines(layout, columns) }
        // New columns move every row, also while the grid was away: the line at the top stays the one showing what it
        // showed, its top aligned, since the old offset was into a row of another height.
        SideEffect {
            val before = memory.columns.intValue
            memory.columns.intValue = columns
            if (before != 0 && before != columns) {
                val old = GalleryLines(layout, before)
                val state = memory.state
                if (old.itemCount > 0) lines.itemFor(old, state.firstVisibleItemIndex.coerceAtMost(old.itemCount - 1))?.let { state.requestScrollToItem(it) }
            }
        }
        PhotoLines(lines, loaded, selected, onAction, memory, sharedTransitionScope, animatedVisibilityScope, haptics)
    }
}

/** As GridCells.Adaptive would: as many columns of at least TILE_MIN as fit across [widthPx] between the padding. */
internal fun galleryColumns(widthPx: Int, density: Density): Int = with(density) {
    maxOf(1, (widthPx - 2 * GRID_PADDING.roundToPx() + GRID_GAP.roundToPx()) / (TILE_MIN.roundToPx() + GRID_GAP.roundToPx()))
}

@Composable
private fun PhotoLines(
    lines: GalleryLines,
    loaded: State<Map<Int, List<PhotoGalleryItem>>>,
    selected: State<Set<Uuid>>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    memory: GridMemory,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    haptics: Haptics,
) {
    val layout = lines.layout
    val gridState = memory.state
    val newestFirst = layout.newestFirst
    val topDay = layout.days.firstOrNull()
    LaunchedEffect(newestFirst, topDay) {
        val sortChanged = memory.newestFirst.let { it != null && it != newestFirst }
        // A new day on top is brought into view only for someone already at the top; further down stays put.
        val newOnTop = memory.topDay.let { it != null && it != topDay } && gridState.firstVisibleItemIndex <= 1
        memory.newestFirst = newestFirst
        memory.topDay = topDay
        if (sortChanged || newOnTop) gridState.scrollToItem(0)
    }
    LaunchedEffect(Unit) {
        val slot = memory.returnToSlot
        val viewed = memory.returnTo
        memory.returnToSlot = null
        memory.returnTo = null
        val index = when {
            slot != null -> lines.itemOf(slot.first, slot.second)
            viewed != null -> lines.itemOf(viewed, loaded.value)
            else -> null
        } ?: return@LaunchedEffect
        if (gridState.layoutInfo.visibleItemsInfo.none { it.index == index }) gridState.scrollToItem(index)
    }
    val currentLines by rememberUpdatedState(lines)
    LaunchedEffect(gridState) {
        var first = true
        snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) null else currentLines.dayOfItem(visible.first().index) to currentLines.dayOfItem(visible.last().index)
        }.collectLatest { days ->
            if (days == null) return@collectLatest
            // Not on every frame of a fling: only where the grid pauses. Not for the first screen either.
            if (!first) delay(HEADERS_AFTER_MILLIS)
            first = false
            onAction(PhotoGalleryUiAction.Showing(days.first, days.second))
        }
    }
    // Settled rather than isScrollInProgress: a finger held still mid-drag is a pause too.
    // A State, not a value: read in each unstarted tile's effect, so a flip doesn't recompose the grid.
    val settled = remember { mutableStateOf(true) }
    val selecting by remember(selected) { derivedStateOf { selected.value.isNotEmpty() } }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .drop(1)
            .collectLatest {
                settled.value = false
                delay(SETTLE_MILLIS)
                settled.value = true
            }
    }
    PhotoScrubber(gridState, lines, haptics) {
        LazyColumn(
            state = gridState,
            verticalArrangement = Arrangement.spacedBy(GRID_GAP),
            // Room for the selection's toolbar always, so starting a selection doesn't move the grid.
            contentPadding = PaddingValues(start = GRID_PADDING, top = GRID_PADDING, end = GRID_PADDING, bottom = GRID_PADDING + TOOLBAR_ROOM),
            // A grid to accessibility services, as the lazy grid was: a line per row, a column per tile.
            modifier = Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(lines.itemCount, lines.columns) },
        ) {
            items(lines.itemCount, key = lines::keyOf, contentType = { if (lines.rowOfItem(it) < 0) DAY_HEADER else PHOTO_ROW }) { item ->
                val position = lines.positionOfItem(item)
                val row = lines.rowOfItem(item)
                if (row < 0) {
                    DayHeader(layout.days[position], item, lines.columns, selecting, loaded, selected, onAction)
                    return@items
                }
                val slots = layout.slotsOf(position)
                val held = loaded.value
                Row(horizontalArrangement = Arrangement.spacedBy(GRID_GAP)) {
                    for (column in 0 until lines.columns) {
                        val slot = row * lines.columns + column
                        val tile = Modifier.weight(1f).semantics { collectionItemInfo = CollectionItemInfo(item, 1, column, 1) }
                        if (slot >= slots) {
                            Spacer(tile)
                            continue
                        }
                        when (val photo = layout.photoAt(position, slot, held)) {
                            null -> PlaceholderCell(tile)
                            else -> PhotoCell(
                                photo, settled, selecting, selected, sharedTransitionScope, animatedVisibilityScope, tile,
                                onShown = { onAction(PhotoGalleryUiAction.ThumbnailShown) },
                                onLongClick = {
                                    haptics.perform(HapticEvent.LongPress)
                                    onAction(PhotoGalleryUiAction.ToggleSelected(photo.fileId))
                                },
                            ) {
                                onAction(if (selecting) PhotoGalleryUiAction.ToggleSelected(photo.fileId) else PhotoGalleryUiAction.Open(photo))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** While selecting, tapping a day picks all its photos, or none if all are picked. */
@Composable
private fun DayHeader(
    day: Int,
    item: Int,
    columns: Int,
    selecting: Boolean,
    loaded: State<Map<Int, List<PhotoGalleryItem>>>,
    selected: State<Set<Uuid>>,
    onAction: (PhotoGalleryUiAction) -> Unit,
) {
    val photos = if (selecting) loaded.value[day] else null
    val allPicked = photos != null && photos.isNotEmpty() && photos.all { it.fileId in selected.value }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .semantics { collectionItemInfo = CollectionItemInfo(item, 1, 0, columns) }
            .then(
                // Until the day's photos are read there's nothing to pick.
                if (photos != null) {
                    Modifier.clickable(
                        onClickLabel = stringResource(if (allPicked) MR.string.photobase_selection_day_clear else MR.string.photobase_selection_day),
                    ) { onAction(PhotoGalleryUiAction.ToggleDay(day)) }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Text(
            // The zone formatMomentDate reads back in, or a new zone shows the day before or after.
            text = formatMomentDate(LocalDate.fromEpochDays(day).atStartOfDayIn(TimeZone.currentSystemDefault())),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        if (selecting) SelectionMark(allPicked, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(20.dp))
    }
}

@Composable
private fun PlaceholderCell(modifier: Modifier) {
    Box(modifier.galleryTile())
}

@Composable
private fun Modifier.galleryTile(): Modifier = aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHighest)


// Bare text and icons over a photo are white on a dark glow, whatever the theme (UI_DESIGN.md).
private val OVER_PHOTO = Color.White
internal const val VIDEO_BADGE_TAG = "galleryVideoBadge"
internal const val VIDEO_BADGE_ICON_TAG = "galleryVideoBadgeIcon"
private val VIDEO_BADGE_ICON = 18.dp
private val VIDEO_BADGE_EDGE = 4.dp
private val VIDEO_BADGE_GAP = 3.dp
private val VIDEO_BADGE_FADE = 8.dp
// The selection mark's corner, which the length keeps out of.
private val VIDEO_BADGE_MARK_ROOM = 30.dp

/**
 * A video tile's length and play icon, across the tile's top. A length that doesn't fit beside the icon (a large font,
 * or the selection mark while [selecting]) is dropped, not clipped.
 */
@Composable
internal fun VideoBadge(durationMs: Long?, modifier: Modifier = Modifier, selecting: Boolean = false) {
    val scrim = MaterialTheme.colorScheme.scrim
    Layout(
        content = {
            Icon(Icons.Outlined.PlayCircle, contentDescription = null, tint = OVER_PHOTO, modifier = Modifier.size(VIDEO_BADGE_ICON).testTag(VIDEO_BADGE_ICON_TAG))
            if (durationMs != null) {
                Text(
                    // A clip under a second isn't 0:00, which reads as no length.
                    text = formatHms(durationMs.coerceAtLeast(1_000)),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        shadow = Shadow(scrim.copy(alpha = 0.6f), blurRadius = 6f),
                    ),
                    color = OVER_PHOTO,
                    maxLines = 1,
                )
            }
        },
        modifier = modifier
            // A glow from the mark's own corner, gone by the selection mark's and by the mark's lower edge.
            .drawWithCache {
                val reach = (size.width - VIDEO_BADGE_MARK_ROOM.toPx()).coerceAtLeast(size.height)
                val corner = Offset(if (layoutDirection == LayoutDirection.Ltr) size.width else 0f, 0f)
                val glow = Brush.radialGradient(
                    0f to scrim.copy(alpha = 0.55f),
                    0.6f to scrim.copy(alpha = 0.35f),
                    1f to Color.Transparent,
                    center = corner,
                    radius = size.height,
                )
                onDrawBehind { scale(reach / size.height, 1f, pivot = corner) { drawRect(glow) } }
            }
            .testTag(VIDEO_BADGE_TAG),
    ) { measurables, constraints ->
        val edge = VIDEO_BADGE_EDGE.roundToPx()
        val gap = VIDEO_BADGE_GAP.roundToPx()
        val icon = measurables[0].measure(Constraints())
        val text = measurables.getOrNull(1)?.measure(Constraints())
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (text?.width?.plus(gap) ?: 0) + icon.width + 2 * edge
        val start = if (selecting) VIDEO_BADGE_MARK_ROOM.roundToPx() else edge
        val length = text?.takeIf { start + it.width + gap + icon.width + edge <= width }
        val height = maxOf(icon.height, length?.height ?: 0)
        layout(width, edge + height + VIDEO_BADGE_FADE.roundToPx()) {
            val iconX = width - edge - icon.width
            icon.placeRelative(iconX, edge + (height - icon.height) / 2)
            length?.placeRelative(iconX - gap - length.width, edge + (height - length.height) / 2)
        }
    }
}

@Composable
private fun PhotoCell(
    item: PhotoGalleryItem,
    settled: State<Boolean>,
    // Read only while selecting, so a grid that isn't doesn't follow the selection.
    selecting: Boolean,
    selection: State<Set<Uuid>>,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
    onShown: () -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    val selected = selecting && item.fileId in selection.value
    // A picked tile draws in from its edges; scaled, not resized, so its thumbnail isn't asked for again.
    val scale = if (selecting) animateFloatAsState(if (selected) SELECTED_SCALE else 1f).value else 1f
    // Once started a tile keeps loading through the next scroll; only leaving the screen cancels it.
    var started by remember(item.fileId) { mutableStateOf(Snapshot.withoutReadObservation { settled.value }) }
    if (!started) LaunchedEffect(item.fileId) {
        snapshotFlow { settled.value }.first { it }
        started = true
    }
    val isVideo = item.payload.isVideo()
    val description = stringResource(if (isVideo) MR.string.photobase_gallery_video else MR.string.photobase_gallery_photo)
    val favorite = if (item.favorite) stringResource(MR.string.photobase_favorite_state) else null
    Box(
        modifier = modifier
            .galleryTile()
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
            .combinedClickable(onLongClickLabel = stringResource(MR.string.photobase_selection_select), onLongClick = onLongClick, onClick = onClick)
            .semantics {
                contentDescription = description
                if (favorite != null) stateDescription = favorite
                if (selecting) this.selected = selected
            },
    ) {
        val imageData = item.rememberTileImageData()
        if (imageData != null) {
            HomebaseImage(
                imageData = imageData,
                // The tile says what it is, also before its thumbnail loads.
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().then(
                    if (scale == 1f) {
                        Modifier
                    } else {
                        Modifier.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                    },
                ),
                onLoaded = onShown,
                deferLoad = !started,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                flightEnd = FlightEnd.ofTile(item.payload.uprightAspect()),
            )
        }
        if (isVideo || item.favorite) {
            // The marks on the photo draw in with it when the tile is picked.
            Box(Modifier.matchParentSize().then(if (scale == 1f) Modifier else Modifier.graphicsLayer { scaleX = scale; scaleY = scale })) {
                if (isVideo) VideoBadge(item.videoLengthMs, selecting = selecting)
                if (item.favorite) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = null,
                        tint = OVER_PHOTO,
                        modifier = Modifier.align(Alignment.BottomStart).startCornerGlow(top = false).padding(4.dp).size(18.dp),
                    )
                }
            }
        }
        if (selecting) {
            // A picked tile's mark is the theme's check, not white: no glow, and it comes back as the photo grows back.
            val glow = if (selected) 0f else ((scale - SELECTED_SCALE) / (1f - SELECTED_SCALE)).coerceIn(0f, 1f)
            SelectionMark(selected, OVER_PHOTO, Modifier.align(Alignment.TopStart).startCornerGlow(top = true, strength = glow).padding(4.dp).size(22.dp))
        }
    }
}

// Of the mark's padded box: strong under the mark, so white reads on a white photo (3:1), and faded out beyond it.
private const val MARK_GLOW_REACH = 1.8f

/** A dark glow from the tile's start corner, behind the white mark this box holds there. */
@Composable
internal fun Modifier.startCornerGlow(top: Boolean, strength: Float = 1f): Modifier {
    if (strength == 0f) return this
    val scrim = MaterialTheme.colorScheme.scrim
    return drawWithCache {
        val reach = size.maxDimension * MARK_GLOW_REACH
        val ltr = layoutDirection == LayoutDirection.Ltr
        val corner = Offset(if (ltr) 0f else size.width, if (top) 0f else size.height)
        val glow = Brush.radialGradient(
            0f to scrim.copy(alpha = 0.6f),
            0.6f to scrim.copy(alpha = 0.45f),
            1f to Color.Transparent,
            center = corner,
            radius = reach,
        )
        // Only the quarter inside the tile: a neighbour's photo stays clear.
        val inside = Offset(if (ltr) 0f else size.width - reach, if (top) 0f else size.height - reach)
        onDrawBehind { drawRect(glow, inside, Size(reach, reach), alpha = strength) }
    }
}
