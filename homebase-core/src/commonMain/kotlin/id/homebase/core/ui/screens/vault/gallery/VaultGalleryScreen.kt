@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault.gallery

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import id.homebase.core.media.subsample.landed
import id.homebase.chat.widget.ViewerBar
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.StreamedFilePreview
import id.homebase.chat.widget.preview.filePreviewKind
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.core.media.MediaPager
import id.homebase.api.file.FileOperationsProvider
import id.homebase.core.ui.screens.vault.VaultEditorTool
import id.homebase.core.ui.screens.vault.VaultUploaderService
import id.homebase.core.ui.screens.vault.components.VaultFileDropdownMenu
import id.homebase.core.ui.screens.vault.components.pageTypeIcon
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.resources.MR
import id.homebase.resources.menu_back
import id.homebase.resources.vault_delete_confirm_action
import id.homebase.resources.vault_delete_confirm_message
import id.homebase.resources.vault_delete_confirm_title
import id.homebase.resources.vault_gallery_delete_last_page_confirm
import id.homebase.resources.vault_gallery_delete_page
import id.homebase.resources.vault_gallery_delete_page_confirm
import id.homebase.resources.vault_gallery_page_counter
import id.homebase.resources.vault_gallery_save_page
import id.homebase.resources.vault_gallery_share_page
import id.homebase.resources.vault_permission_cancel
import id.homebase.chat.services.LocalAttachmentContextStore
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import id.homebase.resources.vault_gallery_send_webdrop
import id.homebase.core.ui.screens.vault.model.webDropGuardKey
import androidx.compose.material.icons.outlined.Redeem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultGalleryScreen(
    file: VaultEntry,
    initialPage: Int,
    onDismiss: () -> Unit,
    onSharePage: (payloadKey: String) -> Unit,
    onSavePage: (payloadKey: String) -> Unit,
    /** Entry-scoped: the WHOLE entry leaves as one self-destructing WebDrop link. */
    onSendAsWebDrop: () -> Unit = {},
    webDropEnabled: Boolean = false,
    onDeletePage: (payloadKey: String) -> Unit,
    onAppendPages: () -> Unit,
    onUpdateLabel: (String?) -> Unit,
    onUpdateNotes: (String?) -> Unit,
    onDeleteEntry: () -> Unit,
    onEditPage: (payloadKey: String, tool: VaultEditorTool) -> Unit = { _, _ -> },
    sections: List<VaultSection>,
    onMoveToSection: (Uuid) -> Unit,
    /** Payload keys whose share/save download is in flight — drives the spinner + disabled state. */
    preparingShareKeys: Set<String> = emptySet(),
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    val localAttachmentStore = koinInject<LocalAttachmentContextStore>()
    val uploaderService = koinInject<VaultUploaderService>()
    val fileOperationsProvider = koinInject<FileOperationsProvider>()
    val pages = file.payloadDescriptors
    if (pages.isEmpty()) return

    val pagerState = rememberPagerState(
        initialPage = initialPage.coerceIn(0, maxOf(0, pages.size - 1)),
        pageCount = { pages.size },
    )

    // Hoisted so the top bar title reflects live edits
    var labelText by remember(file.label) { mutableStateOf(file.label ?: "") }

    var showUI by remember { mutableStateOf(true) }
    var pageToDelete by remember { mutableStateOf<String?>(null) }
    var showDeleteEntryConfirm by remember { mutableStateOf(false) }
    // Only the first page, an image, flies to its tile: its bar and sheet wait for it, as a ViewerBar does. The others fade with theirs.
    val flies by remember(pages) { derivedStateOf { pagerState.settledPage == 0 && pages.first().contentType?.startsWith("image/") == true } }
    val landed by rememberUpdatedState(!flies || animatedVisibilityScope.landed)
    val shownPeek by animateDpAsState(if (showUI && landed) 120.dp else 0.dp)
    // Read where it is used: read here, the sheet's rise recomposes the whole gallery each frame.
    val sheetPeek = { if (landed) shownPeek else 0.dp }
    val colors = remember { darkColorScheme() }
    val scaffoldState = rememberBottomSheetScaffoldState()
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    // Force dark theme — gallery always displays images on a dark background
    MaterialTheme(colorScheme = colors) {
        LaunchedEffect(scaffoldState.bottomSheetState) {
            snapshotFlow { scaffoldState.bottomSheetState.currentValue }.collect { value ->
                if (value == SheetValue.PartiallyExpanded || value == SheetValue.Hidden) {
                    keyboardController?.hide()
                }
            }
        }

        BottomSheetScaffold(
            scaffoldState = scaffoldState,
            sheetPeekHeight = sheetPeek(),
            sheetShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            sheetContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            sheetContentColor = MaterialTheme.colorScheme.onSurface,
            sheetShadowElevation = 8.dp,
            sheetDragHandle = {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier.size(width = 36.dp, height = 4.dp).background(
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(2.dp),
                        ),
                    )
                }
            },
            sheetContent = {
                // The floor now paints under the gesture bar (AppNavHost drops its Bottom inset for
                // this overlay); keep the sheet's own interactive content above it.
                Box(modifier = Modifier.navigationBarsPadding()) {
                    VaultGalleryDetailSheet(
                        file = file,
                        pages = pages,
                        pagerState = pagerState,
                        labelText = labelText,
                        onLabelTextChange = { labelText = it },
                        onAppendPages = onAppendPages,
                        onUpdateLabel = onUpdateLabel,
                        onUpdateNotes = onUpdateNotes,
                        onEditPage = onEditPage,
                        localAttachmentStore = localAttachmentStore,
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.scrim,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                MediaPager(
                    pageCount = pages.size,
                    state = pagerState,
                ) { page ->
                    if (pages.isEmpty()) return@MediaPager
                    val descriptor = pages[page]
                    val isImage = descriptor.contentType?.startsWith("image/") == true
                    val previewKind = remember(file, descriptor) {
                        filePreviewKind(descriptor.contentType ?: file.contentType, file.fileName, descriptor.bytesWritten)
                    }

                    val onTapImage: () -> Unit = {
                        val sheetState = scaffoldState.bottomSheetState
                        if (sheetState.currentValue == SheetValue.Expanded) {
                            scope.launch { sheetState.partialExpand() }
                        } else if (landed) {
                            showUI = !showUI
                        }
                    }

                    if (isImage) {
                        // The grid tile is keyed on the first payload. Any other page has no partner,
                        // and an off-screen first page would fly in from outside the viewport.
                        val isHero = descriptor.key == file.payloadDescriptors.firstOrNull()?.key &&
                            pagerState.settledPage == page
                        VaultZoomableImage(
                            file = file,
                            descriptor = descriptor,
                            localAttachmentStore = localAttachmentStore,
                            onToggleUI = onTapImage,
                            sharedTransitionScope = sharedTransitionScope.takeIf { isHero },
                            animatedVisibilityScope = animatedVisibilityScope.takeIf { isHero },
                            showsHdr = pagerState.settledPage == page,
                        )
                    } else if (previewKind != null) {
                        // Composed only on the settled page: a video fetches and decrypts its whole file.
                        if (previewKind != FilePreviewKind.Video || pagerState.settledPage == page) {
                            Box(
                                Modifier.fillMaxSize().padding(
                                    bottom = if (previewKind == FilePreviewKind.Video) sheetPeek() else 0.dp,
                                ),
                            ) {
                                StreamedFilePreview(
                                    key = descriptor.key,
                                    name = file.fileName,
                                    kind = previewKind,
                                    load = {
                                        withContext(Dispatchers.Default) {
                                            uploaderService.downloadPayload(file, descriptor.key, cache = previewKind == FilePreviewKind.Video)?.path
                                        }
                                    },
                                    discard = { path -> runCatching { fileOperationsProvider.deleteTempFile(path) } },
                                    onTap = onTapImage,
                                    contentPadding = if (previewKind == FilePreviewKind.Video) PaddingValues() else PaddingValues(
                                        top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp,
                                    ),
                                )
                            }
                        }
                    } else {
                        GalleryPageNonImage(
                            file = file,
                            descriptor = descriptor,
                            onToggleUI = onTapImage,
                        )
                    }
                }

                if (pages.size > 1) {
                    ViewerBar(
                        visible = !showUI,
                        waiting = !landed,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 140.dp),
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        PageIndicatorPill(
                            currentPage = pagerState.currentPage + 1,
                            totalPages = pages.size,
                        )
                    }
                }

                ViewerBar(
                    visible = showUI,
                    waiting = !landed,
                    modifier = Modifier.align(Alignment.TopCenter),
                    enter = fadeIn() + slideInVertically { -it },
                    exit = fadeOut() + slideOutVertically { -it },
                ) {
                    val currentPage = pagerState.currentPage
                    val currentDescriptor = pages.getOrNull(currentPage)

                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    text = labelText.ifBlank { null }
                                        ?: file.noteDisplayTitle
                                        ?: file.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (pages.size > 1) {
                                    Text(
                                        text = stringResource(
                                            MR.string.vault_gallery_page_counter,
                                            currentPage + 1,
                                            pages.size,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(MR.string.menu_back),
                                )
                            }
                        },
                        actions = {
                            if (currentDescriptor != null) {
                                val isPreparing = currentDescriptor.key in preparingShareKeys
                                IconButton(
                                    onClick = { onSharePage(currentDescriptor.key) },
                                    enabled = !isPreparing,
                                ) {
                                    if (isPreparing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = stringResource(MR.string.vault_gallery_share_page),
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onSavePage(currentDescriptor.key) },
                                    enabled = !isPreparing,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Download,
                                        contentDescription = stringResource(MR.string.vault_gallery_save_page),
                                    )
                                }
                            }
                            // Entry-scoped, unlike its page-scoped neighbours: the whole entry
                            // (all pages) leaves as ONE drop - the point of a WebDrop bundle.
                            if (webDropEnabled) {
                                val isPreparingWebDrop = webDropGuardKey(file) in preparingShareKeys
                                IconButton(
                                    onClick = onSendAsWebDrop,
                                    enabled = !isPreparingWebDrop,
                                ) {
                                    if (isPreparingWebDrop) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.Redeem,
                                            contentDescription = stringResource(MR.string.vault_gallery_send_webdrop),
                                        )
                                    }
                                }
                            }
                            VaultFileDropdownMenu(
                                file = file,
                                onShare = { currentDescriptor?.let { onSharePage(it.key) } },
                                onSendAsWebDrop = if (webDropEnabled) {
                                    { onSendAsWebDrop() }
                                } else {
                                    null
                                },
                                onDelete = { showDeleteEntryConfirm = true },
                                onDeletePage = { currentDescriptor?.let { pageToDelete = it.key } },
                                sections = sections,
                                onMoveToSection = onMoveToSection,
                                iconTint = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                        ),
                    )
                }
            }
        }
    }

    pageToDelete?.let { payloadKey ->
        val isLastPage = pages.size <= 1
        val confirmMessage = if (isLastPage) {
            stringResource(MR.string.vault_gallery_delete_last_page_confirm)
        } else {
            stringResource(MR.string.vault_gallery_delete_page_confirm)
        }

        AlertDialog(
            onDismissRequest = { pageToDelete = null },
            title = {
                Text(stringResource(MR.string.vault_gallery_delete_page))
            },
            text = {
                Text(confirmMessage)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pageToDelete = null
                        onDeletePage(payloadKey)
                    },
                ) {
                    Text(
                        text = stringResource(MR.string.vault_delete_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pageToDelete = null }) {
                    Text(stringResource(MR.string.vault_permission_cancel))
                }
            },
        )
    }

    if (showDeleteEntryConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteEntryConfirm = false },
            title = {
                Text(stringResource(MR.string.vault_delete_confirm_title))
            },
            text = {
                Text(stringResource(MR.string.vault_delete_confirm_message, file.label ?: file.fileName))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteEntryConfirm = false
                        onDeleteEntry()
                    },
                ) {
                    Text(
                        text = stringResource(MR.string.vault_delete_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteEntryConfirm = false }) {
                    Text(stringResource(MR.string.vault_permission_cancel))
                }
            },
        )
    }
}

@Composable
private fun PageIndicatorPill(
    currentPage: Int,
    totalPages: Int,
) {
    Box(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = stringResource(MR.string.vault_gallery_page_counter, currentPage, totalPages),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
        )
    }
}

@Composable
private fun GalleryPageNonImage(
    file: VaultEntry,
    descriptor: PayloadDescriptor,
    onToggleUI: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(onTap = { onToggleUI() })
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier.size(96.dp).background(
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
                    shape = RoundedCornerShape(24.dp),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = file.pageTypeIcon(descriptor),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(48.dp),
                )
            }
            descriptor.contentType?.let { ct ->
                Text(
                    text = ct,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
            }
        }
    }
}
