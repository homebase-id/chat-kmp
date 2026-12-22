@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import id.homebase.core.widget.AdaptiveSheetEdge
import id.homebase.resources.profile_card_theme_shuffle
import id.homebase.resources.storage_full_upload_failed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.core.ui.screens.profile.PhotoRemovalConfirmDialog
import id.homebase.core.ui.screens.contactbook.rememberNewCircleAction
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.resources.profile_card_content_save_failed
import id.homebase.resources.profile_card_read_only
import id.homebase.resources.profile_card_read_only_reason
import id.homebase.resources.profile_card_read_only_title
import id.homebase.resources.profile_card_not_saved
import id.homebase.resources.profile_card_design_locked_title
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import kotlin.math.ceil
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import id.homebase.resources.action_undo
import id.homebase.resources.profile_card_redo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import id.homebase.core.widget.WithTooltip
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.ui.semantics.role
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.core.widget.ProvideOpenOverlays
import id.homebase.core.widget.ReportOverlay
import id.homebase.core.util.isDesktopOrWeb
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.SnackbarResult
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.ui.screens.profile.ProfileAvatarEditAction
import id.homebase.core.ui.screens.profile.photoImageData
import id.homebase.core.ui.screens.profile.ProfileAvatarEditEvent
import id.homebase.core.ui.screens.profile.ProfileAvatarEditViewModel
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.profile_card_link_page_image_missing
import id.homebase.resources.profile_card_link_image_failed_network
import id.homebase.resources.profile_card_link_image_failed_storage
import id.homebase.resources.profile_card_link_image_failed_session
import id.homebase.resources.profile_card_link_image_failed_permission
import id.homebase.resources.profile_card_link_image_failed
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.resources.menu_back
import id.homebase.resources.close
import id.homebase.resources.profile_card_design_action
import id.homebase.resources.profile_card_preview
import id.homebase.resources.profile_card_preview_desktop
import id.homebase.resources.profile_card_preview_mobile
import id.homebase.resources.profile_card_audience_editing
import id.homebase.resources.profile_card_design_save_failed
import id.homebase.resources.profile_card_save_needs_permission
import id.homebase.resources.profile_card_discard_confirm
import id.homebase.resources.profile_card_discard_keep
import id.homebase.resources.profile_card_discard_message
import id.homebase.resources.profile_card_discard_title
import id.homebase.resources.profile_card_circle_unsupported
import id.homebase.resources.profile_card_error
import id.homebase.resources.save
import kotlin.math.roundToInt
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import id.homebase.resources.profile_card_import_undo
import id.homebase.resources.profile_card_import_public_confirm
import id.homebase.resources.profile_card_make_public_message
import id.homebase.resources.profile_card_make_public_title
import id.homebase.resources.profile_card_nameless_public_confirm
import id.homebase.resources.profile_card_nameless_public_message
import id.homebase.resources.profile_card_nameless_public_title
import id.homebase.resources.profile_card_content_now_hidden
import id.homebase.resources.profile_card_content_now_public
import id.homebase.resources.profile_card_own_photo_failed
import id.homebase.resources.profile_card_own_photo_failed_network
import id.homebase.resources.profile_card_own_photo_failed_permission
import id.homebase.resources.profile_card_own_photo_failed_session
import id.homebase.resources.profile_card_own_photo_failed_storage
import id.homebase.api.client.FailureKind
import id.homebase.resources.profile_card_content_removed_from_card
import id.homebase.resources.profile_avatar_edit_error_upload
import id.homebase.resources.profile_avatar_edit_error_too_large
import id.homebase.resources.profile_avatar_edit_error_delete
import id.homebase.resources.cancel
import id.homebase.resources.profile_edit_title

private val COMPACT_HEIGHT = 760.dp
private val COMPACT_TILE_WIDTH = 88.dp
private val COMPACT_TILE_CORNER = 16.dp

internal enum class ContentLayout { PanelOnly, Wide, CompactHeader }

internal fun contentLayout(cardsEnabled: Boolean, wide: Boolean, shortWindow: Boolean): ContentLayout = when {
    !cardsEnabled -> ContentLayout.PanelOnly
    wide -> ContentLayout.Wide
    shortWindow -> ContentLayout.PanelOnly
    else -> ContentLayout.CompactHeader
}
private val WIDE_LAYOUT_MIN_WIDTH = 840.dp
private val WIDE_PANEL_WIDTH = 440.dp
// Room for every tool and the picked one's name once the window can spare it.
private val ROOMY_PANEL_WIDTH = 488.dp
private val ROOMY_LAYOUT_MIN_WIDTH = 1080.dp
private val TOOL_PANE_WIDTH = 400.dp
private val PREVIEW_MAX_WIDTH = 440.dp
// Past the site's 768 CSS px breakpoint, where it lays the card out as its wide page.
private val DESKTOP_PREVIEW_WIDTH = 1024.dp
private val PREVIEW_SIDE_INSET = 16.dp
private val PREVIEW_FADE_HEIGHT = 40.dp
private val DESIGN_LABEL_HEIGHT = 36.dp
private val DESIGN_STRIP_HEIGHT = 136.dp
private val DESIGN_TILE_MIN_WIDTH = 80.dp
private val DESIGN_TILE_MAX_WIDTH = 128.dp
private val DESIGN_TILE_SPACING = 12.dp
private val DESIGN_STRIP_INSET = 20.dp
// Leaves the card about half a 6.1" phone's screen; a taller tool scrolls inside the panel.
private const val PANEL_MAX_SHARE = 0.45f
private const val HERO_PULSE_SCALE = 0.97f
private val WIDE_CHIP_GAP = 12.dp
private const val DISABLED_TILE_ALPHA = 0.38f
private val TILE_CORNER = 12.dp
private val TILE_RING = 3.dp
// The ring's width plus the gap between it and the preview.
private val TILE_RING_INSET = 5.dp
private val TILE_BADGE_SIZE = 20.dp
private val TILE_LABEL_BLEED = 8.dp
private const val LARGE_TILE_GROWTH = 1.25f
// Tiles kept in view before the selected one, so the strip opens on its first design whenever the choice allows.
private const val PEEK_LEAD = 2

@Composable
fun ProfileCardEditorScreen(
    viewModel: ProfileCardViewModel,
    avatarViewModel: ProfileAvatarEditViewModel,
    onBack: () -> Unit,
    onNavigateToCropper: (requestId: Uuid, square: Boolean) -> Unit,
    // Off, it edits the profile behind the cards without drawing or designing one.
    cardsEnabled: Boolean = true,
    // Opened straight on the design picker, back leaves the editor instead of stepping to the content list.
    openDesign: Boolean = false,
) {
    ProvideOpenOverlays {
        ProfileCardEditor(viewModel, avatarViewModel, onBack, onNavigateToCropper, cardsEnabled, openDesign)
    }
}

@Composable
private fun ProfileCardEditor(
    viewModel: ProfileCardViewModel,
    avatarViewModel: ProfileAvatarEditViewModel,
    onBack: () -> Unit,
    onNavigateToCropper: (requestId: Uuid, square: Boolean) -> Unit,
    cardsEnabled: Boolean,
    openDesign: Boolean,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val avatarState by avatarViewModel.state.collectAsStateWithLifecycle()
    val host by viewModel.host.collectAsStateWithLifecycle()
    val tiles by viewModel.introTiles.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uriHandler = getUriHandler()
    val errAvatarUpload = stringResource(MR.string.profile_avatar_edit_error_upload)
    val errAvatarTooLarge = stringResource(MR.string.profile_avatar_edit_error_too_large)
    val errStorageFull = stringResource(MR.string.storage_full_upload_failed)
    val errAvatarDelete = stringResource(MR.string.profile_avatar_edit_error_delete)
    val importUndo = stringResource(MR.string.profile_card_import_undo)
    val errCard = stringResource(MR.string.profile_card_error)
    val errSave = stringResource(MR.string.profile_card_design_save_failed)
    val errCircleUnsupported = stringResource(MR.string.profile_card_circle_unsupported)
    val errContent = stringResource(MR.string.profile_card_content_save_failed)
    val errNeedsPermission = stringResource(MR.string.profile_card_save_needs_permission)

    val newCircle = rememberNewCircleAction { id -> viewModel.onCircleCreated(id) }
    LaunchedEffect(viewModel) {
        if (cardsEnabled) viewModel.startHost()
        viewModel.onContentEditorShown()
    }
    DisposableEffect(viewModel) {
        onDispose {
            viewModel.onEditorClosed()
            viewModel.onEditorLeft()
            viewModel.onPreviewDiscarded()
        }
    }
    // Reverting before the pop keeps the viewer from fading in on the unsaved preview.
    val leave = {
        viewModel.onPreviewDiscarded()
        onBack()
    }
    var mode by rememberSaveable { mutableStateOf(if (openDesign && cardsEnabled) EditorMode.Design else EditorMode.Content) }
    var designOpened by remember { mutableStateOf(false) }
    LaunchedEffect(mode) {
        if (mode == EditorMode.Design) {
            designOpened = true
        } else if (designOpened) {
            designOpened = false
            viewModel.onEditorClosed()
        }
    }
    var confirmDiscard by remember { mutableStateOf(false) }
    val backToContent = {
        viewModel.onPreviewDiscarded()
        mode = EditorMode.Content
    }
    val closeDesign = if (openDesign) leave else backToContent
    val requestBack = {
        when {
            // A failed save keeps the edit here and says so; left, the edit and the outcome would be lost.
            uiState.isSavingDesign -> Unit
            mode == EditorMode.Content -> leave()
            uiState.hasUnsavedChanges -> confirmDiscard = true
            else -> closeDesign()
        }
    }
    @Suppress("DEPRECATION") BackHandler { requestBack() }
    if (confirmDiscard) {
        DiscardDialog(onKeep = { confirmDiscard = false }, onDiscard = { confirmDiscard = false; closeDesign() })
    }
    viewModel.permission?.let { ExtendPermissionDialog(viewModel = it) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onEditorResumed() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is ProfileCardEvent.OpenLink -> uriHandler.openUrl(event.url)
                ProfileCardEvent.DesignSaved -> onBack()
                ProfileCardEvent.DesignSaveFailed -> launch { snackbarHostState.showSnackbar(errSave) }
                ProfileCardEvent.CardFailed -> launch { snackbarHostState.showSnackbar(errCard) }
                ProfileCardEvent.CircleCardsUnsupported -> launch { snackbarHostState.showSnackbar(errCircleUnsupported) }
                ProfileCardEvent.ContentSaveFailed -> launch { snackbarHostState.showSnackbar(errContent) }
                ProfileCardEvent.NeedsPermission -> launch { snackbarHostState.showSnackbar(errNeedsPermission) }
                ProfileCardEvent.ImportUndoExpired -> snackbarHostState.currentSnackbarData?.dismiss()
                is ProfileCardEvent.AudienceChanged -> launch {
                    val result = snackbarHostState.showSnackbar(
                        message = TranslationUtil.getString(
                            if (event.nowPublic) MR.string.profile_card_content_now_public else MR.string.profile_card_content_now_hidden,
                            event.itemLabel,
                        ),
                        actionLabel = importUndo,
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.onAudienceUndone()
                }
                ProfileCardEvent.ContentRemovedFromCard -> launch {
                    val result = snackbarHostState.showSnackbar(
                        message = TranslationUtil.getString(MR.string.profile_card_content_removed_from_card),
                        actionLabel = importUndo,
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.onAudienceUndone()
                }
                is ProfileCardEvent.NavigateToCropper -> {
                    viewModel.onCropperOpening()
                    onNavigateToCropper(event.requestId, false)
                }
                is ProfileCardEvent.OwnPhotoFailed -> launch { snackbarHostState.showSnackbar(ownPhotoFailure(event)) }
                is ProfileCardEvent.LinkImageFailed -> launch { snackbarHostState.showSnackbar(linkImageFailure(event)) }
                ProfileCardEvent.LinkPageImageMissing -> launch {
                    snackbarHostState.showSnackbar(TranslationUtil.getString(MR.string.profile_card_link_page_image_missing))
                }
                is ProfileCardEvent.ShareImage, ProfileCardEvent.ShareFailed, ProfileCardEvent.CircleDeleteFailed, is ProfileCardEvent.CardSent, ProfileCardEvent.CardSendFailed -> Unit
            }
        }
    }

    var ownPhotoUse by remember { mutableStateOf(OwnPhotoUse.BACKGROUND) }
    val ownPhotoPicker = rememberFilePickerLauncher(type = FileKitType.Image) { file ->
        if (file != null) viewModel.onOwnPhotoPicked(file, ownPhotoUse)
    }
    val ownUploaded = uiState.overrides.ownPhoto != null
    val ownImage = uiState.ownPhotoImage
    val ownUploading = uiState.isUploadingOwnPhoto
    val ownPhoto = remember(ownUploaded, ownImage, ownUploading, ownPhotoPicker, viewModel) {
        OwnPhotoUi(
            uploaded = ownUploaded,
            image = ownImage,
            uploading = ownUploading,
            onUpload = { use ->
                ownPhotoUse = use
                ownPhotoPicker.launch()
            },
            onRemove = viewModel::onOwnPhotoRemoved,
        )
    }
    var pickFor by remember { mutableStateOf<CardAudience?>(null) }
    val photoPicker = rememberFilePickerLauncher(type = FileKitType.Image) { file ->
        val target = pickFor
        if (file != null && target != null) {
            avatarViewModel.onAction(
                ProfileAvatarEditAction.PhotoPicked(
                    visibility = target.photoVisibility,
                    file = file,
                    circleId = (target as? CardAudience.Circle)?.id,
                    saveOnCrop = true,
                ),
            )
        }
    }
    LaunchedEffect(avatarViewModel) {
        avatarViewModel.events.collect { event ->
            when (event) {
                is ProfileAvatarEditEvent.NavigateToCropper -> onNavigateToCropper(event.requestId, true)
                is ProfileAvatarEditEvent.PhotoSaved -> viewModel.onPhotoChanged()
                is ProfileAvatarEditEvent.UploadFailed -> launch { snackbarHostState.showSnackbar(errAvatarUpload) }
                is ProfileAvatarEditEvent.UploadTooLarge -> launch { snackbarHostState.showSnackbar(errAvatarTooLarge) }
                is ProfileAvatarEditEvent.StorageFull -> launch { snackbarHostState.showSnackbar(errStorageFull) }
                is ProfileAvatarEditEvent.DeleteFailed -> launch { snackbarHostState.showSnackbar(errAvatarDelete) }
                ProfileAvatarEditEvent.Back -> Unit
            }
        }
    }
    val card = uiState.selectedAudience
    val circle = card as? CardAudience.Circle
    val cardPhoto = uiState.attributes.photoFor(card)
    val photoSlot = if (circle == null) avatarState.anonymous else avatarState.circleSlot(circle.id)
    val photoUi = CardPhotoUi(
        photo = cardPhoto,
        own = cardPhoto != null && cardPhoto.id == uiState.attributes.ownPhotoFor(card)?.id,
        canChange = circle == null || avatarState.circlePhotosSupported,
        busy = avatarState.isLoading || photoSlot.isUploading || photoSlot.isDeleting || photoSlot.pendingCroppedAvatar != null,
        linkThumbs = uiState.ownPhotoImages,
    )

    CardExpressiveTheme {
        ProfileCardEditorContent(
            uiState = uiState,
            mode = mode,
            onBack = requestBack,
            onSelect = viewModel::onDesignSelected,
            onOption = viewModel::onOptionSelected,
            onBackdrop = viewModel::onBackdropSelected,
            onBlockOrder = viewModel::onBlockOrderChanged,
            onStyle = viewModel::onStyleSelected,
            onCustomColours = viewModel::onCustomColours,
            onColourFix = viewModel::onColourFix,
            onButtonColours = viewModel::onButtonColours,
            onUndo = viewModel::onUndo,
            onRedo = viewModel::onRedo,
            onTheme = viewModel::onThemeSelected,
            onShuffle = viewModel::onShuffle,
            onSave = viewModel::onSaveDesign,
            photo = photoUi,
            ownPhoto = ownPhoto,
            showCard = cardsEnabled,
            host = host,
            tiles = tiles,
            onCaptureTiles = viewModel::captureEditorTiles,
            onSelectCard = viewModel::onCardSelected,
            onRetryLoad = viewModel::onRetry,
            onChangePhoto = {
                pickFor = card
                photoPicker.launch()
            },
            onRemovePhoto = {
                avatarViewModel.onAction(ProfileAvatarEditAction.RemoveRequested(card.photoVisibility, circle?.id))
            },
            snackbarHostState = snackbarHostState,
            onContentAudience = viewModel::onContentAudienceChosen,
            onFieldShown = viewModel::onFieldShown,
            onLinkFeatured = viewModel::onLinkFeatured,
            onSectionShown = viewModel::onSectionShown,
            onFieldsReordered = viewModel::onFieldsReordered,
            onContentEdit = viewModel::onContentEdited,
            onContentDelete = viewModel::onContentDeleted,
            onContentAdd = viewModel::onContentAdded,
            onNewCircle = newCircle.takeIf { uiState.circleCardsSupported },
            onDesign = { mode = EditorMode.Design }.takeIf { cardsEnabled },
        ) { layoutWidth ->
            val backdrop by cardEdgeColor(uiState.paintedBottomArgb, uiState.design)
            val designCover by viewModel.designCover.collectAsStateWithLifecycle()
            DisposableEffect(viewModel) {
                viewModel.onDesignCoverDrawn(true)
                onDispose { viewModel.onDesignCoverDrawn(false) }
            }
            CardSurface(
                uiState = uiState,
                host = host,
                backdrop = { backdrop },
                onRetry = viewModel::onRetry,
                paintWhileAttached = viewModel::paintWhileAttached,
                modifier = Modifier.fillMaxSize(),
                layoutWidth = layoutWidth,
                shape = MaterialTheme.shapes.extraLargeIncreased,
                cover = designCover,
                coverHeld = uiState.isSwitchingDesign,
                onCoverShown = viewModel::onDesignCoverShown,
                skeleton = true,
            )
        }
        if (avatarState.removalToConfirm != null) ReportOverlay()
        PhotoRemovalConfirmDialog(avatarState.removalToConfirm, avatarViewModel::onAction)
        uiState.pendingPublic?.let { pending ->
            MakePublicDialog(itemLabel = pending.itemLabel, onConfirm = viewModel::onPublicConfirmed, onDismiss = viewModel::onPublicCancelled)
        }
        if (uiState.pendingNameless != null) {
            NamelessPublicDialog(onConfirm = viewModel::onNamelessConfirmed, onDismiss = viewModel::onNamelessCancelled)
        }
    }
}

@Composable
internal fun MakePublicDialog(itemLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ReportOverlay()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Public, contentDescription = null) },
        title = { Text(stringResource(MR.string.profile_card_make_public_title), textAlign = TextAlign.Center) },
        text = { Text(stringResource(MR.string.profile_card_make_public_message, itemLabel)) },
        confirmButton = {
            Button(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text(stringResource(MR.string.profile_card_import_public_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(MR.string.cancel)) }
        },
    )
}

@Composable
internal fun NamelessPublicDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ReportOverlay()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Public, contentDescription = null) },
        title = { Text(stringResource(MR.string.profile_card_nameless_public_title), textAlign = TextAlign.Center) },
        text = { Text(stringResource(MR.string.profile_card_nameless_public_message)) },
        confirmButton = {
            Button(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text(stringResource(MR.string.profile_card_nameless_public_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(MR.string.cancel)) }
        },
    )
}

/** Stateless so the capture test can render it around a stand-in for the card. */
@Composable
internal fun ProfileCardEditorContent(
    uiState: ProfileCardUiState,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
    onSave: () -> Unit,
    onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
    snackbarHostState: SnackbarHostState,
    onStyle: (ResolvedCardStyle) -> Unit = {},
    onCustomColours: (CardPalette) -> Unit = {},
    onColourFix: (ColourFix) -> Unit = {},
    onButtonColours: (CardPalette) -> Unit = {},
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
    onTheme: (CardTheme) -> Unit = {},
    onShuffle: () -> Unit = {},
    mode: EditorMode = EditorMode.Design,
    photo: CardPhotoUi = CardPhotoUi(photo = null, own = false, canChange = false, busy = false),
    ownPhoto: OwnPhotoUi? = null,
    showCard: Boolean = true,
    host: CardHost? = null,
    tiles: Map<String, ImageBitmap> = emptyMap(),
    onCaptureTiles: suspend () -> Unit = {},
    onSelectCard: (CardAudience) -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onChangePhoto: () -> Unit = {},
    onRemovePhoto: () -> Unit = {},
    onContentAudience: (Uuid, ProfileAudience) -> Unit = { _, _ -> },
    onFieldShown: (Uuid, Boolean) -> Unit = { _, _ -> },
    onLinkFeatured: (Uuid, Boolean) -> Unit = { _, _ -> },
    onSectionShown: (String, Boolean) -> Unit = { _, _ -> },
    onFieldsReordered: (List<Uuid>) -> Unit = {},
    onContentEdit: (Uuid, Map<String, String>, ProfileAudience, LinkThumbEdit?) -> Unit = { _, _, _, _ -> },
    onContentDelete: (Uuid) -> Unit = {},
    onContentAdd: (String, Map<String, String>, LinkThumbEdit?) -> Unit = { _, _, _ -> },
    onNewCircle: (() -> Unit)? = null,
    onDesign: (() -> Unit)? = null,
    preview: @Composable BoxScope.(layoutWidth: Dp) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
            val widePanelWidth = if (maxWidth >= ROOMY_LAYOUT_MIN_WIDTH) ROOMY_PANEL_WIDTH else WIDE_PANEL_WIDTH
            val contentLayout = contentLayout(showCard, wide, maxHeight < COMPACT_HEIGHT)
            val metrics = when {
                wide -> PanelMetrics.Wide
                maxHeight < COMPACT_HEIGHT -> PanelMetrics.Compact
                else -> PanelMetrics.Regular
            }
            // The viewer's sheet width: the preview lays the card out there and scales it down, so it wraps like the saved card.
            val cardWidth = minOf(maxWidth, WIDE_SHEET_MAX_WIDTH)
            val contentOpen = mode == EditorMode.Content
            val railed = contentLayout == ContentLayout.Wide && !contentOpen && !uiState.isCircleReadOnly
            var previewOpen by rememberSaveable { mutableStateOf(false) }
            var previewWidth by rememberSaveable { mutableStateOf(PreviewWidth.Desktop) }
            val previewing = previewOpen && contentOpen && showCard
            @Suppress("DEPRECATION") BackHandler(enabled = previewing) { previewOpen = false }
            val density = LocalDensity.current
            var wideCard by remember { mutableStateOf(IntSize.Zero) }
            val panelMaxHeight = maxHeight * PANEL_MAX_SHARE
            // A content change lands on the card, so the card answers it with a brief pulse.
            val heroPulse = remember { Animatable(1f) }
            val pulseIn = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
            val pulseOut = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
            val seenSaves = remember { uiState.contentSaves }
            LaunchedEffect(uiState.contentSaves) {
                if (uiState.contentSaves == seenSaves) return@LaunchedEffect
                heroPulse.animateTo(HERO_PULSE_SCALE, pulseIn)
                heroPulse.animateTo(1f, pulseOut)
            }
            val previewEdge by cardEdgeColor(uiState.paintedBottomArgb, uiState.design)
            val colourSheet = remember { AdaptiveSheetEdge() }
            val panel: @Composable (Modifier, Shape) -> Unit = { modifier, shape ->
                EditorPanel(
                    uiState = uiState,
                    onSelect = onSelect,
                    onOption = onOption,
                    onBackdrop = onBackdrop,
                    onBlockOrder = onBlockOrder,
                    onStyle = onStyle,
                    onCustomColours = onCustomColours,
                    onColourFix = onColourFix,
                    onButtonColours = onButtonColours,
                    onTheme = onTheme,
                    onShuffle = onShuffle,
                    showCardsButton = showCard,
                    onContentAudience = onContentAudience,
                    onFieldShown = onFieldShown,
                    onLinkFeatured = onLinkFeatured,
                    onSectionShown = onSectionShown,
                    onFieldsReordered = onFieldsReordered,
                    onContentEdit = onContentEdit,
                    onContentDelete = onContentDelete,
                    onRetry = onRetryLoad,
                    onContentAdd = onContentAdd,
                    mode = mode,
                    photo = photo,
                    ownPhoto = ownPhoto,
                    onChangePhoto = onChangePhoto,
                    onRemovePhoto = onRemovePhoto,
                    metrics = metrics,
                    shape = shape,
                    colourSheet = colourSheet,
                    railed = railed,
                    modifier = modifier,
                )
            }
            if (previewing) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { previewOpen = false }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(MR.string.close))
                        }
                        Text(
                            text = stringResource(MR.string.profile_card_preview),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
                        )
                        Spacer(Modifier.size(48.dp))
                    }
                    CardPreviewFrame(
                        keepProportions = false,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = PREVIEW_SIDE_INSET, end = PREVIEW_SIDE_INSET, bottom = metrics.gap),
                    ) { preview(cardWidth) }
                }
            } else Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EditorTopBar(
                    audience = uiState.selectedAudience,
                    showsChip = !wide,
                    readOnly = uiState.isCircleReadOnly,
                    unsaved = uiState.isUnsavedCard,
                    onBack = onBack,
                    title = if (contentOpen) stringResource(MR.string.profile_edit_title) else null,
                    onPreview = { previewOpen = true }.takeIf { contentOpen && showCard },
                    onDesign = onDesign.takeIf { contentOpen && contentLayout == ContentLayout.PanelOnly },
                    onSave = onSave.takeIf { !contentOpen && !uiState.isCircleReadOnly },
                    canSave = uiState.canSaveDesign,
                    isSaving = uiState.isSavingDesign,
                    onUndo = onUndo.takeIf { !contentOpen && !uiState.isCircleReadOnly },
                    onRedo = onRedo,
                    canUndo = uiState.canUndo,
                    canRedo = uiState.canRedo,
                )
                if (contentOpen && uiState.cards.size > 1) {
                    CardSwitcher(
                        cards = uiState.cards.map { it.audience },
                        selected = uiState.selectedAudience,
                        circles = uiState.circles,
                        onSelect = onSelectCard,
                        onNewCircle = onNewCircle,
                        modifier = Modifier.padding(bottom = metrics.gap),
                    )
                }
                if (!showCard || (contentOpen && contentLayout == ContentLayout.PanelOnly)) {
                    ContentPage(Modifier.weight(1f).fillMaxWidth()) {
                        panel(it.widthIn(max = WIDE_SHEET_MAX_WIDTH).fillMaxWidth(), cardSheetShape())
                    }
                } else if (contentOpen && contentLayout == ContentLayout.CompactHeader) {
                    val selectedCard = uiState.cards.firstOrNull { it.audience == uiState.selectedAudience }
                    val capturing = host != null && uiState.cards.isNotEmpty()
                    LaunchedEffect(capturing, host, uiState.contentSaves, uiState.selectedAudience, uiState.cards, uiState.postsVersion) {
                        if (capturing) onCaptureTiles()
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        // Occluded by the opaque column above it: the host only has to be attached for the snapshot.
                        if (capturing && !isDesktopOrWeb()) {
                            CardHostView(
                                host = host,
                                modifier = Modifier.size(width = CAPTURE_HOST_WIDTH, height = CAPTURE_HOST_WIDTH / CARD_THUMB_ASPECT),
                                layoutWidth = CAPTURE_LAYOUT_WIDTH,
                            )
                        }
                        ContentPage(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer),
                            above = if (selectedCard != null) COMPACT_TILE_WIDTH / CARD_THUMB_ASPECT + metrics.gap else 0.dp,
                            header = {
                                if (selectedCard != null) {
                                    val shape = RoundedCornerShape(COMPACT_TILE_CORNER)
                                    val previewLabel = stringResource(MR.string.profile_card_preview)
                                    Row(
                                        modifier = Modifier.padding(bottom = metrics.gap),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CardStill(
                                            card = selectedCard,
                                            still = tiles[audienceKey(selectedCard.audience)],
                                            modifier = Modifier
                                                .width(COMPACT_TILE_WIDTH)
                                                .aspectRatio(CARD_THUMB_ASPECT)
                                                .clip(shape)
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                                                .clickable(role = Role.Button) { previewOpen = true }
                                                .semantics { contentDescription = previewLabel },
                                        )
                                        if (onDesign != null) DesignButton(onDesign)
                                    }
                                }
                            },
                        ) {
                            panel(it.widthIn(max = WIDE_SHEET_MAX_WIDTH).fillMaxWidth(), cardSheetShape())
                        }
                    }
                } else if (wide) {
                    val desktopPreview = previewWidth == PreviewWidth.Desktop
                    // Two columns that start and end on the same lines: the audience over its card, and the panel beside them.
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = if (railed) 0.dp else 24.dp, end = 24.dp, bottom = 24.dp, top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (railed) {
                            panel(
                                Modifier.width(RAIL_WIDTH + TOOL_PANE_WIDTH).fillMaxHeight(),
                                MaterialTheme.shapes.extraLargeIncreased,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f, fill = desktopPreview || railed).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(WIDE_CHIP_GAP),
                        ) {
                            val chipDescription = stringResource(MR.string.profile_card_audience_editing, audienceLabel(uiState.selectedAudience))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.widthIn(max = with(density) { wideCard.width.toDp() }.takeIf { it > 0.dp } ?: Dp.Unspecified),
                            ) {
                                AudienceChip(
                                    audience = uiState.selectedAudience,
                                    locked = uiState.isCircleReadOnly,
                                    unsaved = uiState.isUnsavedCard,
                                    elevated = false,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .clearAndSetSemantics { contentDescription = chipDescription },
                                )
                                PreviewWidthToggle(selected = previewWidth, onSelect = { previewWidth = it })
                                if (contentOpen && onDesign != null) DesignButton(onDesign)
                            }
                            CardPreviewFrame(
                                keepProportions = !desktopPreview,
                                maxWidth = if (desktopPreview) Dp.Infinity else PREVIEW_MAX_WIDTH,
                                alignment = Alignment.TopCenter,
                                onCardSize = { wideCard = it },
                                modifier = Modifier.weight(1f).then(if (desktopPreview) Modifier.fillMaxWidth() else Modifier),
                            ) { preview(if (desktopPreview) DESKTOP_PREVIEW_WIDTH else cardWidth) }
                        }
                        if (!railed) {
                            panel(
                                Modifier.width(widePanelWidth).then(if (contentOpen) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                                MaterialTheme.shapes.extraLargeIncreased,
                            )
                        }
                    }
                } else {
                    CardPreviewFrame(
                        keepProportions = false,
                        // A failure sits on a neutral plate, which a fade in the card's colour would only stain.
                        fadeInto = if (uiState.loadFailed || uiState.cardFailed) null else ({ previewEdge }),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = PREVIEW_SIDE_INSET, vertical = metrics.gap)
                            .graphicsLayer {
                                scaleX = heroPulse.value
                                scaleY = heroPulse.value
                            }
                            .fitAbove(colourSheet),
                    ) { preview(cardWidth) }
                    panel(
                        Modifier.widthIn(max = WIDE_SHEET_MAX_WIDTH).fillMaxWidth().heightIn(max = panelMaxHeight),
                        cardSheetShape(),
                    )
                }
            }
            // Over the panel, not the card: iOS and desktop draw the native card view above any Compose overlay.
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 8.dp),
            )
        }
    }
}

// The bar and card tabs above stay put; the panel and whatever sits over it scroll as one page, the panel filling what's left.
@Composable
private fun ContentPage(
    modifier: Modifier,
    above: Dp = 0.dp,
    header: @Composable () -> Unit = {},
    panel: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val rest = (maxHeight - above).coerceAtLeast(0.dp)
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            header()
            panel(Modifier.heightIn(min = rest))
        }
    }
}

// The colour sheet covers the lower half, so the card shrinks into the space above it, following the sheet as it moves.
// Resized rather than scaled: the card is a native view, which ignores a graphicsLayer and lays its page out at the preview's width.
private fun Modifier.fitAbove(sheet: AdaptiveSheetEdge): Modifier = composed {
    var windowTop by remember { mutableFloatStateOf(0f) }
    onGloballyPositioned { windowTop = it.positionInWindow().y }.layout { measurable, constraints ->
        val room = sheet.top?.let { it - windowTop - FIT_ABOVE_GAP.toPx() }
        val fit = room?.let { (it / constraints.maxHeight).coerceIn(MIN_FIT_ABOVE, 1f) } ?: 1f
        val width = (constraints.maxWidth * fit).roundToInt()
        val placeable = measurable.measure(Constraints.fixed(width, (constraints.maxHeight * fit).roundToInt()))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place((constraints.maxWidth - width) / 2, 0) }
    }
}

private val FIT_ABOVE_GAP = 8.dp
private const val MIN_FIT_ABOVE = 0.4f

private class PanelMetrics(val body: Dp, val gap: Dp, val edge: Dp) {
    companion object {
        val Regular = PanelMetrics(body = 144.dp, gap = 8.dp, edge = 16.dp)
        val Compact = PanelMetrics(body = 144.dp, gap = 8.dp, edge = 8.dp)
        val Wide = PanelMetrics(body = 236.dp, gap = 12.dp, edge = 24.dp)
    }
}

/**
 * On a phone the card is drawn at nearly the viewer's own width and runs past the frame's bottom, where it scrolls as it
 * does in the viewer; shrinking it to fit made a poster of it. A wide window has the height to show it whole.
 */
@Composable
private fun CardPreviewFrame(
    keepProportions: Boolean,
    modifier: Modifier = Modifier,
    maxWidth: Dp = PREVIEW_MAX_WIDTH,
    alignment: Alignment = Alignment.Center,
    fadeInto: (() -> Color)? = null,
    onCardSize: ((IntSize) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.extraLargeIncreased
    Box(modifier = modifier, contentAlignment = alignment) {
        Box(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .then(
                    if (keepProportions) Modifier.aspectRatio(CARD_THUMB_ASPECT, matchHeightConstraintsFirst = true)
                    else Modifier.fillMaxSize(),
                )
                .then(if (onCardSize != null) Modifier.onSizeChanged(onCardSize) else Modifier)
                .clip(shape)
                // Sets the card off the page when its own colour is close to the backdrop's.
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        ) {
            content()
            // The card scrolls on past the frame; the edge fades into its own ground so no line is left half-drawn.
            if (fadeInto != null) {
                Spacer(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(PREVIEW_FADE_HEIGHT)
                        .drawBehind {
                            val color = fadeInto()
                            drawRect(Brush.verticalGradient(listOf(color.copy(alpha = 0f), color)))
                        },
                )
            }
        }
    }
}

internal enum class PreviewWidth { Desktop, Mobile }

@Composable
private fun PreviewWidthToggle(selected: PreviewWidth, onSelect: (PreviewWidth) -> Unit) {
    val options = PreviewWidth.entries
    Row(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val label = stringResource(
                when (option) {
                    PreviewWidth.Desktop -> MR.string.profile_card_preview_desktop
                    PreviewWidth.Mobile -> MR.string.profile_card_preview_mobile
                },
            )
            WithTooltip(label) {
                ToggleButton(
                    checked = option == selected,
                    onCheckedChange = { onSelect(option) },
                    shapes = connectedButtonShapes(index, options.size),
                    modifier = Modifier.semantics { role = Role.RadioButton },
                ) {
                    Icon(
                        imageVector = when (option) {
                            PreviewWidth.Desktop -> Icons.Outlined.Computer
                            PreviewWidth.Mobile -> Icons.Outlined.Smartphone
                        },
                        contentDescription = label,
                    )
                }
            }
        }
    }
}

@Composable
private fun DesignButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), modifier = modifier) {
        Icon(Icons.Outlined.Palette, contentDescription = stringResource(MR.string.profile_card_design_action))
    }
}

@Composable
private fun EditorTopBar(
    audience: CardAudience,
    showsChip: Boolean,
    readOnly: Boolean,
    unsaved: Boolean,
    onBack: () -> Unit,
    title: String? = null,
    onPreview: (() -> Unit)? = null,
    onDesign: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
    canSave: Boolean = false,
    isSaving: Boolean = false,
    onUndo: (() -> Unit)? = null,
    onRedo: () -> Unit = {},
    canUndo: Boolean = false,
    canRedo: Boolean = false,
) {
    val editing = stringResource(MR.string.profile_card_audience_editing, audienceLabel(audience))
    val readOnlyLabel = stringResource(MR.string.profile_card_read_only)
    val unsavedLabel = stringResource(MR.string.profile_card_not_saved)
    val saveLabel = stringResource(MR.string.save)
    val chipDescription = when {
        readOnly -> "$editing. $readOnlyLabel"
        unsaved -> "$editing. $unsavedLabel"
        else -> editing
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        ) {
            IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(MR.string.menu_back),
                )
            }
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
                )
            } else {
                // The viewer's chip, static here: which card is edited is decided before the design opens.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .clearAndSetSemantics { if (showsChip) contentDescription = chipDescription },
                ) {
                    if (showsChip) AudienceChip(audience = audience, locked = readOnly, unsaved = unsaved, elevated = false)
                }
            }
            if (onDesign != null) DesignButton(onDesign)
            if (onUndo != null) {
                IconButton(onClick = onUndo, enabled = canUndo && !isSaving, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(MR.string.action_undo))
                }
                IconButton(onClick = onRedo, enabled = canRedo && !isSaving, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(MR.string.profile_card_redo))
                }
            }
            if (onPreview != null) {
                val previewLabel = stringResource(MR.string.profile_card_preview)
                WithTooltip(previewLabel, below = true) {
                    IconButton(onClick = onPreview, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Outlined.Visibility, contentDescription = previewLabel)
                    }
                }
            } else if (onSave != null) {
                FilledIconButton(
                    onClick = { if (!isSaving) onSave() },
                    enabled = canSave || isSaving,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.semantics { contentDescription = saveLabel },
                ) {
                    SaveGlyph(isSaving = isSaving, size = 24.dp)
                }
            } else {
                // Balances the back button so the audience chip sits centred.
                Spacer(Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun EditorPanel(
    uiState: ProfileCardUiState,
    onSelect: (String) -> Unit,
    onOption: (CardOption, String?) -> Unit,
    onBackdrop: (String, CardBackdrop) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
    onStyle: (ResolvedCardStyle) -> Unit,
    onCustomColours: (CardPalette) -> Unit,
    onColourFix: (ColourFix) -> Unit,
    onButtonColours: (CardPalette) -> Unit,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
    showCardsButton: Boolean,
    onContentAudience: (Uuid, ProfileAudience) -> Unit,
    onFieldShown: (Uuid, Boolean) -> Unit,
    onLinkFeatured: (Uuid, Boolean) -> Unit,
    onSectionShown: (String, Boolean) -> Unit,
    onFieldsReordered: (List<Uuid>) -> Unit,
    onContentEdit: (Uuid, Map<String, String>, ProfileAudience, LinkThumbEdit?) -> Unit,
    onContentDelete: (Uuid) -> Unit,
    onRetry: () -> Unit,
    onContentAdd: (String, Map<String, String>, LinkThumbEdit?) -> Unit,
    mode: EditorMode,
    photo: CardPhotoUi,
    ownPhoto: OwnPhotoUi?,
    onChangePhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    metrics: PanelMetrics,
    shape: Shape,
    colourSheet: AdaptiveSheetEdge,
    railed: Boolean,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    val design = uiState.design
    val isSaving = uiState.isSavingDesign
    val styles = remember(design) { cardStylesFor(design) }
    val custom = remember(styles, uiState.overrides, design) { customStyle(styles, uiState.overrides, design) }
    val designHeight = maxOf(DESIGN_STRIP_HEIGHT * fontScale.coerceAtLeast(1f), metrics.body - TOOLBAR_HEIGHT - metrics.gap * 2)
    val items = remember(uiState.attributes, uiState.circles, uiState.selectedAudience, uiState.cards) { uiState.contentItems }
    val backdropImages = remember(uiState.attributes, uiState.selectedAudience, uiState.headerImage) {
        listOfNotNull(
            uiState.attributes.photoFor(uiState.selectedAudience)?.photoImageData()?.let { CardBackgrounds.PHOTO to it },
            uiState.headerImage?.takeIf { uiState.coverAvailable }?.let { CardBackgrounds.HEADER to it },
        ).toMap()
    }
    // Not state: read only when the colour sheet opens, so placing the panel recomposes nothing.
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    // Railed, the options draw their own pane beside the rail.
    Surface(
        color = if (railed) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
        modifier = modifier.onPlaced { placed[0] = it },
    ) {
        // Content scrolls with the page around the panel, so nothing in here scrolls on its own.
        if (mode == EditorMode.Content && uiState.cards.isEmpty()) {
            Box(Modifier.navigationBarsPadding().padding(vertical = metrics.edge)) {
                ContentLoading(failed = uiState.loadFailed, onRetry = onRetry)
            }
            return@Surface
        }
        if (mode == EditorMode.Content) {
            CardContentEditor(
                card = uiState.selectedAudience,
                items = items,
                circles = uiState.circles,
                photo = photo,
                enabled = !uiState.isContentBusy && !uiState.loadFailed,
                busy = uiState.isContentBusy,
                showCardsButton = showCardsButton,
                onAudience = onContentAudience,
                onFieldShown = onFieldShown,
                featuredLink = uiState.selectedCard?.overrides?.fields?.featured,
                onLinkFeatured = onLinkFeatured,
                hiddenSections = uiState.selectedCard?.overrides?.fields.hiddenSectionKinds(),
                onSectionShown = onSectionShown,
                onFieldsReordered = onFieldsReordered,
                onEdit = onContentEdit,
                onDelete = onContentDelete,
                onAdd = onContentAdd,
                onChangePhoto = onChangePhoto,
                onRemovePhoto = onRemovePhoto,
                edge = metrics.edge,
            )
            return@Surface
        }
        // Bounded, not scrolled: the open tool scrolls inside the panel, under the height cap.
        Column(
            modifier = if (railed) Modifier else Modifier
                .navigationBarsPadding()
                .padding(top = metrics.edge, bottom = metrics.edge),
            verticalArrangement = Arrangement.spacedBy(metrics.gap),
        ) {
            if (uiState.isCircleReadOnly) {
                ReadOnlyCard(designName = stringResource(designLabel(design)), modifier = Modifier.padding(horizontal = 16.dp))
                return@Column
            }
            CardOptionsPanel(
                design = design,
                overrides = uiState.overrides,
                shuffled = uiState.shuffled,
                replacedBackdrop = uiState.replacedBackdrop,
                enabled = !isSaving,
                onOption = onOption,
                onBlockOrder = onBlockOrder,
                images = backdropImages,
                onBackdrop = onBackdrop,
                styles = styles,
                custom = custom,
                onStyle = onStyle,
                onCustomColours = onCustomColours,
                onColourFix = onColourFix,
                onButtonColours = onButtonColours,
                onSelect = onSelect,
                designsEnabled = !uiState.loadFailed && !uiState.isSavingDesign,
                onTheme = onTheme,
                onShuffle = onShuffle,
                coverAvailable = uiState.coverAvailable,
                ownPhoto = ownPhoto,
                bannerSource = uiState.bannerSource,
                gap = metrics.gap,
                hasLinks = uiState.contentItems.any { it.type == ProfileAttributeTypes.LINK && it.shown },
                designHeight = designHeight,
                colourSheet = colourSheet,
                panelTop = { placed[0]?.takeIf { it.isAttached }?.positionInWindow()?.y },
                railed = railed,
                modifier = Modifier.fillMaxWidth().weight(1f, fill = railed),
            )
        }
    }
}

@Composable
private fun ReadOnlyCard(designName: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerHighest,
        contentColor = colors.onSurface,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            CookieBadge(
                icon = Icons.Outlined.Lock,
                container = colors.secondaryContainer,
                content = colors.onSecondaryContainer,
                size = 48.dp,
                iconSize = 22.dp,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(MR.string.profile_card_read_only_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(MR.string.profile_card_read_only_reason),
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = colors.onSurfaceVariant,
                )
                Surface(
                    shape = CircleShape,
                    color = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Text(
                        text = stringResource(MR.string.profile_card_design_locked_title, designName),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

// The glyph and the indicator share one slot, so saving never changes the button's width.
@Composable
private fun SaveGlyph(isSaving: Boolean, size: Dp) {
    Crossfade(isSaving, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), modifier = Modifier.size(size)) { saving ->
        if (saving) {
            LoadingIndicator(modifier = Modifier.size(size), color = LocalContentColor.current)
        } else {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(size))
        }
    }
}

@Composable
internal fun LayoutStrip(
    selected: String,
    enabled: Boolean,
    dimmed: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val designs = CardDesign.all
    val selectedIndex = designs.indexOf(selected)
    CardTileStrip(count = designs.size, selectedIndex = selectedIndex, key = { designs[it] }, modifier = modifier) { index, labelHeight, tileModifier ->
        val design = designs[index]
        DesignTile(
            label = stringResource(designLabel(design)),
            selected = index == selectedIndex,
            enabled = enabled,
            dimmed = dimmed,
            labelHeight = labelHeight,
            onClick = { onSelect(design) },
            modifier = tileModifier,
        ) { CardDesignThumbnail(design = design, modifier = it) }
    }
}

// Shuffle leads, styled as an action: it is never marked, and after a roll no theme is marked either.
@Composable
internal fun ThemeStrip(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    dimmed: Boolean,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    shuffled: Boolean = false,
) {
    val themes = remember(design) { themesFor(design) }
    val theme = remember(themes, overrides) { themes.firstOrNull { overrides.isTheme(it, design) } }
    val selectedIndex = if (shuffled || theme == null) -1 else themes.indexOf(theme) + 1
    var spins by remember { mutableIntStateOf(0) }
    val spin by animateFloatAsState(spins * 180f, MaterialTheme.motionScheme.fastSpatialSpec())
    val colors = MaterialTheme.colorScheme
    CardTileStrip(count = 1 + themes.size, selectedIndex = selectedIndex, key = { themes.getOrNull(it - 1)?.id ?: "shuffle" }, modifier = modifier) { index, labelHeight, tileModifier ->
        val itemTheme = themes.getOrNull(index - 1)
        DesignTile(
            label = stringResource(itemTheme?.label ?: MR.string.profile_card_theme_shuffle),
            selected = index == selectedIndex,
            enabled = enabled,
            dimmed = dimmed,
            labelHeight = labelHeight,
            onClick = { if (itemTheme != null) onTheme(itemTheme) else { spins++; onShuffle() } },
            modifier = tileModifier,
            role = if (itemTheme == null) Role.Button else Role.RadioButton,
        ) {
            if (itemTheme != null) {
                CardThemeThumbnail(itemTheme, design, it)
            } else {
                Box(it.background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Shuffle, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.graphicsLayer { rotationZ = spin })
                }
            }
        }
    }
}

// The Layout, Themes and Palette rows share it, so their tiles are one size and switching between them keeps the row's height.
@Composable
internal fun CardTileStrip(
    count: Int,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    key: ((Int) -> Any)? = null,
    tile: @Composable (index: Int, labelHeight: Dp, modifier: Modifier) -> Unit,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (selectedIndex - PEEK_LEAD).coerceAtLeast(0))
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val labelHeight = DESIGN_LABEL_HEIGHT * fontScale
    // Large text widens the tiles rather than cutting their names; the strip then scrolls with a peek.
    val minTile = DESIGN_TILE_MIN_WIDTH * fontScale.coerceAtMost(LARGE_TILE_GROWTH)
    if (LocalWrapChoices.current) {
        BoxWithConstraints(modifier = modifier) {
            val room = maxWidth - DESIGN_STRIP_INSET * 2 + DESIGN_TILE_SPACING
            val columns = minOf(ceil(room / (DESIGN_TILE_MAX_WIDTH + DESIGN_TILE_SPACING)).toInt(), (room / (minTile + DESIGN_TILE_SPACING)).toInt()).coerceAtLeast(1)
            val itemWidth = room / columns - DESIGN_TILE_SPACING
            // The grid outgrows the pane, so the picked tile is scrolled into view, as the strip leads with it.
            val reveal = remember { BringIntoViewRequester() }
            LaunchedEffect(Unit) {
                withFrameNanos {}
                if (selectedIndex >= 0) reveal.bringIntoView()
            }
            FlowRow(
                maxItemsInEachRow = columns,
                horizontalArrangement = Arrangement.spacedBy(DESIGN_TILE_SPACING),
                verticalArrangement = Arrangement.spacedBy(DESIGN_TILE_SPACING),
                modifier = Modifier.fillMaxWidth().padding(horizontal = DESIGN_STRIP_INSET).selectableGroup(),
            ) {
                (0 until count).forEach {
                    val size = Modifier.size(itemWidth, itemWidth / CARD_THUMB_ASPECT + labelHeight)
                    tile(it, labelHeight, if (it == selectedIndex) size.bringIntoViewRequester(reveal) else size)
                }
            }
        }
        return
    }
    BoxWithConstraints(modifier = modifier) {
        val byHeight = (maxHeight - labelHeight) * CARD_THUMB_ASPECT
        val fitAll = (maxWidth - DESIGN_STRIP_INSET * 2 - DESIGN_TILE_SPACING * (count - 1)) / count
        // Every tile in view when they fit; otherwise the next one shows half, so the strip reads as "keep going".
        val byWidth = if (fitAll >= minTile) {
            fitAll
        } else {
            val shown = ((maxWidth - DESIGN_STRIP_INSET) / (minTile + DESIGN_TILE_SPACING)).toInt().coerceAtLeast(1)
            (maxWidth - DESIGN_STRIP_INSET - DESIGN_TILE_SPACING * shown) / (shown + 0.5f)
        }
        val itemWidth = minOf(byHeight, byWidth, DESIGN_TILE_MAX_WIDTH)
        val itemHeight = itemWidth / CARD_THUMB_ASPECT + labelHeight
        if (fitAll >= minTile) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DESIGN_TILE_SPACING, Alignment.CenterHorizontally),
                modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = DESIGN_STRIP_INSET).selectableGroup(),
            ) {
                (0 until count).forEach { tile(it, labelHeight, Modifier.size(itemWidth, itemHeight)) }
            }
        } else {
            LazyRow(
                state = state,
                horizontalArrangement = Arrangement.spacedBy(DESIGN_TILE_SPACING),
                contentPadding = PaddingValues(horizontal = DESIGN_STRIP_INSET),
                modifier = Modifier.align(Alignment.Center).fillMaxWidth().height(itemHeight).wheelScrollsRow(state).selectableGroup(),
            ) {
                items(count, key = key) { index -> tile(index, labelHeight, Modifier.size(itemWidth, itemHeight)) }
            }
        }
    }
}

@Composable
internal fun DesignTile(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    dimmed: Boolean,
    labelHeight: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.RadioButton,
    description: String = label,
    thumbnail: @Composable (Modifier) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val colors = MaterialTheme.colorScheme
    val ring by animateFloatAsState(if (selected) 1f else 0f, motion.fastEffectsSpec())
    val badge by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec())
    // A blocked picker dims as a whole, the choice included, so nothing in it looks live.
    val dim = if (dimmed) DISABLED_TILE_ALPHA else 1f
    val inner = RoundedCornerShape(TILE_CORNER)
    val outer = RoundedCornerShape(TILE_CORNER + TILE_RING_INSET)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Column(
        modifier = modifier
            .selectable(selected, interactions, null, enabled, role, onClick)
            .handCursor(enabled)
            .semantics { contentDescription = description },
    ) {
        // The ring sits outside the preview with a gap, so a picked tile still shows all of it.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(CARD_THUMB_ASPECT)
                .graphicsLayer { alpha = dim }
                .border(TILE_RING, colors.primary.copy(alpha = ring), outer)
                .focusRing(focused, outer, colors.secondary),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(TILE_RING_INSET)
                    .clip(inner)
                    .indication(interactions, LocalIndication.current)
                    .border(1.dp, colors.outlineVariant, inner),
            ) { thumbnail(Modifier.fillMaxSize()) }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer {
                        alpha = badge
                        scaleX = badge
                        scaleY = badge
                    }
                    .size(TILE_BADGE_SIZE)
                    .background(colors.primary, CircleShape)
                    .border(2.dp, colors.surfaceContainerLow, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(12.dp))
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(labelHeight), contentAlignment = Alignment.TopCenter) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = (if (selected) colors.primary else colors.onSurfaceVariant).copy(alpha = dim),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                // Wider than the tile by most of the gap between tiles, so names like "Boarding pass" fit.
                modifier = Modifier.padding(top = 4.dp).layout { measurable, constraints ->
                    val width = constraints.maxWidth + TILE_LABEL_BLEED.roundToPx()
                    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                    layout(constraints.maxWidth, placeable.height) { placeable.place((constraints.maxWidth - width) / 2, 0) }
                },
            )
        }
    }
}

internal enum class EditorMode { Content, Design }

@Composable
private fun DiscardDialog(onKeep: () -> Unit, onDiscard: () -> Unit) {
    ReportOverlay()
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(MR.string.profile_card_discard_title)) },
        text = { Text(stringResource(MR.string.profile_card_discard_message)) },
        confirmButton = { TextButton(onClick = onDiscard) { Text(stringResource(MR.string.profile_card_discard_confirm)) } },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(MR.string.profile_card_discard_keep)) } },
    )
}

private suspend fun linkImageFailure(event: ProfileCardEvent.LinkImageFailed): String = when (event.kind) {
    FailureKind.Network, FailureKind.Server -> TranslationUtil.getString(MR.string.profile_card_link_image_failed_network)
    FailureKind.StorageFull -> TranslationUtil.getString(MR.string.profile_card_link_image_failed_storage)
    FailureKind.SessionExpired -> TranslationUtil.getString(MR.string.profile_card_link_image_failed_session)
    FailureKind.PermissionDenied -> TranslationUtil.getString(MR.string.profile_card_link_image_failed_permission)
    else -> event.reason?.let { TranslationUtil.getString(MR.string.profile_card_link_image_failed, it) }
        ?: TranslationUtil.getString(MR.string.profile_avatar_edit_error_upload)
}

private suspend fun ownPhotoFailure(event: ProfileCardEvent.OwnPhotoFailed): String = when (event.kind) {
    FailureKind.Network, FailureKind.Server -> TranslationUtil.getString(MR.string.profile_card_own_photo_failed_network)
    FailureKind.StorageFull -> TranslationUtil.getString(MR.string.profile_card_own_photo_failed_storage)
    FailureKind.SessionExpired -> TranslationUtil.getString(MR.string.profile_card_own_photo_failed_session)
    FailureKind.PermissionDenied -> TranslationUtil.getString(MR.string.profile_card_own_photo_failed_permission)
    else -> event.reason?.let { TranslationUtil.getString(MR.string.profile_card_own_photo_failed, it) }
        ?: TranslationUtil.getString(MR.string.profile_avatar_edit_error_upload)
}
