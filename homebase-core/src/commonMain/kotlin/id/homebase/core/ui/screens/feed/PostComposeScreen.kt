package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.BasicRichTextEditor
import id.homebase.api.video.VideoCompressionService
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.widget.ComposerLinkPreview
import id.homebase.chat.widget.LinkDialogState
import id.homebase.chat.widget.LinkPreviewCard
import id.homebase.chat.widget.MarkdownLinkDialogHost
import id.homebase.chat.widget.SelectionFormatBar
import id.homebase.chat.widget.selectionFormattingMenu
import id.homebase.chat.widget.applyFormatShortcut
import id.homebase.chat.widget.LinkPreviewLoadingCard
import id.homebase.chat.widget.rememberComposerLinkPreview
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.api.file.contentType
import id.homebase.core.camera.CameraModes
import id.homebase.core.ui.navigation.LocalPaneCloseGuard
import id.homebase.core.ui.navigation.PaneHeader
import id.homebase.core.ui.screens.feed.widget.QuotedPost
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.rememberCameraManager
import id.homebase.core.widget.DiscardChangesDialog
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.WithTooltip
import id.homebase.core.util.usesPointerUx
import id.homebase.core.widget.EmojiAutocomplete
import id.homebase.core.widget.composerKeyHandler
import id.homebase.core.widget.rememberComposerAutocompleteController
import id.homebase.core.emoji.EmojiShortcodeEffect
import id.homebase.resources.MR
import id.homebase.resources.feed_compose_add_media
import id.homebase.resources.feed_compose_add_pdf
import id.homebase.resources.feed_compose_article
import id.homebase.resources.feed_compose_article_journal
import id.homebase.resources.feed_compose_article_journal_hint
import id.homebase.resources.feed_compose_article_opens_browser
import id.homebase.resources.feed_compose_article_title
import id.homebase.resources.feed_compose_attachment_image
import id.homebase.resources.feed_compose_attachment_video
import id.homebase.resources.feed_compose_camera
import id.homebase.resources.feed_compose_caption_placeholder
import id.homebase.resources.feed_compose_caption_placeholder_repost
import id.homebase.resources.feed_compose_post
import id.homebase.resources.feed_compose_posting
import id.homebase.resources.feed_compose_remove_attachment
import id.homebase.resources.feed_compose_title
import id.homebase.resources.menu_back
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import kotlin.uuid.Uuid

private val ComposerMaxWidth = 640.dp

internal val PostComposeDialogWidth = 680.dp

// Journal's PWA "New Note" shortcut: opens straight into a fresh note.
private const val JournalNewArticleUrl = "https://journal.cloudx.run/?action=new"

@Composable
fun PostComposeScreen(
    viewModel: PostComposeViewModel = koinViewModel(),
    onClose: () -> Unit,
    dialog: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                PostComposeEvent.Dismiss -> onClose()
                is PostComposeEvent.ShowSnackbar -> snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    val linkPreview = rememberComposerLinkPreview(
        text = { viewModel.caption.annotatedString.text },
        staged = uiState.linkPreview,
        onStagedChange = viewModel::setLinkPreview,
        state = viewModel.linkPreview,
    )

    val galleryLauncher = rememberFilePickerLauncher(
        type = FileKitType.ImageAndVideo,
        mode = FileKitMode.Multiple(),
    ) { files ->
        if (files.isNullOrEmpty()) return@rememberFilePickerLauncher
        viewModel.addAttachments(files.map { it.toPendingMedia() })
    }
    val pdfLauncher = rememberFilePickerLauncher(
        type = FileKitType.File(extensions = listOf("pdf")),
        mode = FileKitMode.Multiple(),
    ) { files ->
        if (files.isNullOrEmpty()) return@rememberFilePickerLauncher
        viewModel.addAttachments(files.map { it.toPendingMedia() })
    }
    val cameraLauncher = rememberCameraManager(CameraModes.PhotoAndVideo) { file ->
        file?.let { viewModel.addAttachments(listOf(it.toPendingMedia())) }
    }

    PostComposeContent(
        state = uiState,
        snackbarHostState = snackbarHostState,
        onClose = onClose,
        onPost = viewModel::submit,
        caption = viewModel.caption,
        onAddMedia = { galleryLauncher.launch() },
        onAddPdf = { pdfLauncher.launch() },
        onCamera = if (cameraLauncher.supported) cameraLauncher::launch else null,
        onRemoveAttachment = viewModel::removeAttachment,
        linkPreview = linkPreview,
        dialog = dialog,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PostComposeContent(
    state: PostComposeUiState,
    snackbarHostState: SnackbarHostState,
    onClose: () -> Unit,
    onPost: () -> Unit,
    caption: RichTextState,
    onAddMedia: () -> Unit,
    onAddPdf: () -> Unit,
    onCamera: (() -> Unit)?,
    onRemoveAttachment: (Uuid) -> Unit,
    linkPreview: ComposerLinkPreview? = null,
    dialog: Boolean = false,
) {
    var discardConfirmOpen by remember { mutableStateOf(false) }
    val takeOverClose: () -> Boolean = {
        when {
            // A send runs in the ViewModel's scope, so leaving mid-send would cancel it.
            state.isPosting -> true
            state.hasDraft -> {
                discardConfirmOpen = true
                true
            }
            else -> false
        }
    }
    val currentTakeOverClose by rememberUpdatedState(takeOverClose)
    val paneCloseGuard = LocalPaneCloseGuard.current
    DisposableEffect(paneCloseGuard) {
        paneCloseGuard?.value = { currentTakeOverClose() }
        onDispose { paneCloseGuard?.value = { false } }
    }
    ScreenBackHandler(enabled = state.isPosting || state.hasDraft) { takeOverClose() }

    if (discardConfirmOpen) {
        DiscardChangesDialog(
            onKeepEditing = { discardConfirmOpen = false },
            onDiscard = {
                discardConfirmOpen = false
                onClose()
            },
        )
    }

    val requestClose = { if (!takeOverClose()) onClose() }
    val linkDialog = remember { LinkDialogState() }
    MarkdownLinkDialogHost(caption, linkDialog)
    val openLinkDialog = remember(caption) { { linkDialog.open(caption) } }

    if (dialog) Column(modifier = Modifier.imePadding()) {
        Box {
            PaneHeader(
                title = stringResource(MR.string.feed_compose_title),
                onDismiss = requestClose,
                enabled = !state.isPosting,
            )
            if (state.isPosting) {
                LinearWavyProgressIndicator(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
            }
        }
        ComposerBody(
            state = state,
            caption = caption,
            onPost = onPost,
            onLink = openLinkDialog,
            onRemoveAttachment = onRemoveAttachment,
            linkPreview = linkPreview,
            emptyCaptionMinHeight = 360.dp,
            modifier = Modifier.weight(1f, fill = false),
        )
        SnackbarHost(snackbarHostState)
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ComposerActions(state, onAddMedia, onAddPdf, onCamera)
            Spacer(modifier = Modifier.weight(1f))
            PostButton(state = state, onPost = onPost)
        }
    } else Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            Box(
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.TopCenter,
            ) {
                TopAppBar(
                    modifier = Modifier.widthIn(max = ComposerMaxWidth),
                    title = { Text(stringResource(MR.string.feed_compose_title)) },
                    navigationIcon = {
                        IconButton(
                            onClick = requestClose,
                            enabled = !state.isPosting,
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(MR.string.menu_back),
                            )
                        }
                    },
                    actions = { PostButton(state = state, onPost = onPost, modifier = Modifier.padding(end = 12.dp)) },
                )
                if (state.isPosting) {
                    LinearWavyProgressIndicator(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    )
                }
            }
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.widthIn(max = ComposerMaxWidth).fillMaxWidth()) {
                    HorizontalFloatingToolbar(expanded = true) {
                        ComposerActions(state, onAddMedia, onAddPdf, onCamera)
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            ComposerBody(
                state = state,
                caption = caption,
                onPost = onPost,
                onLink = openLinkDialog,
                onRemoveAttachment = onRemoveAttachment,
                linkPreview = linkPreview,
                emptyCaptionMinHeight = 160.dp,
                modifier = Modifier.widthIn(max = ComposerMaxWidth).fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ComposerBody(
    state: PostComposeUiState,
    caption: RichTextState,
    onPost: () -> Unit,
    onLink: () -> Unit,
    onRemoveAttachment: (Uuid) -> Unit,
    linkPreview: ComposerLinkPreview?,
    emptyCaptionMinHeight: Dp,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        state.selfOdinId?.let { self ->
            val authorName = state.selfName ?: self.domainName
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IdentityAvatar(
                    odinId = self,
                    displayName = authorName,
                    options = AvatarOptions(size = 48.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = authorName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (authorName != self.domainName) {
                        Text(
                            text = self.domainName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        CaptionField(
            state = caption,
            onPost = onPost,
            onLink = onLink,
            enabled = !state.isPosting,
            isRepost = state.isRepost,
            modifier = Modifier.heightIn(
                min = if (state.attachments.isEmpty() && !state.isRepost) emptyCaptionMinHeight else 72.dp,
            ),
        )

        if (!state.isRepost && state.attachments.isNotEmpty()) {
            AttachmentThumbnailRow(
                attachments = state.attachments,
                enabled = !state.isPosting,
                onRemove = onRemoveAttachment,
            )
        }

        if (state.attachments.isEmpty() && linkPreview != null) {
            val staged = state.linkPreview
            val loadingUrl = linkPreview.loadingUrl
            val linkModifier = Modifier.padding(horizontal = 16.dp)
            when {
                staged != null -> LinkPreviewCard(
                    linkPreview = staged,
                    modifier = linkModifier,
                    isCompact = true,
                    onCancel = linkPreview::remove.takeUnless { state.isPosting },
                )
                loadingUrl != null -> LinkPreviewLoadingCard(url = loadingUrl, onCancel = linkPreview::cancelLoading, modifier = linkModifier)
            }
        }

        state.embeddedPost?.let { embedded ->
            QuotedPost(
                embedded = embedded,
                authorName = state.embeddedAuthorName,
                selfOdinId = state.selfOdinId,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
private fun CaptionField(
    state: RichTextState,
    onPost: () -> Unit,
    onLink: () -> Unit,
    enabled: Boolean,
    isRepost: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    val placeholder = stringResource(
        if (isRepost) MR.string.feed_compose_caption_placeholder_repost
        else MR.string.feed_compose_caption_placeholder,
    )
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val autocomplete = rememberComposerAutocompleteController()
    EmojiShortcodeEffect(state)
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        BasicRichTextEditor(
            state = state,
            enabled = enabled,
            textStyle = textStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            onTextLayout = { layout = it },
            modifier = modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .selectionFormattingMenu(state, onLink)
                .composerKeyHandler(
                    autocomplete = autocomplete,
                    enterSendsMessage = false,
                    shiftEnterSends = false,
                    onSend = onPost,
                    onLink = onLink,
                    onFormat = remember(state) { state::applyFormatShortcut },
                ),
            decorationBox = { inner ->
                Box {
                    if (state.annotatedString.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = textStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    inner()
                    SelectionFormatBar(state, layout, focused, onLink)
                }
            },
        )
        EmojiAutocomplete(state = state, controller = autocomplete, enabled = focused && usesPointerUx())
    }
}

@Composable
private fun ComposerActions(
    state: PostComposeUiState,
    onAddMedia: () -> Unit,
    onAddPdf: () -> Unit,
    onCamera: (() -> Unit)?,
) {
    val enabled = !state.isPosting
    if (!state.isRepost) {
        ToolbarAction(Icons.Outlined.AddPhotoAlternate, MR.string.feed_compose_add_media, enabled, onAddMedia)
        ToolbarAction(Icons.Outlined.PictureAsPdf, MR.string.feed_compose_add_pdf, enabled, onAddPdf)
        if (onCamera != null) {
            ToolbarAction(Icons.Outlined.PhotoCamera, MR.string.feed_compose_camera, enabled, onCamera)
        }
    }
    ArticleButton(enabled = enabled)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ToolbarAction(icon: ImageVector, label: StringResource, enabled: Boolean, onClick: () -> Unit) {
    val text = stringResource(label)
    WithTooltip(text) {
        IconButton(onClick = onClick, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
            Icon(icon, contentDescription = text)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ArticleButton(enabled: Boolean) {
    val uriHandler = getUriHandler()
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled, shapes = ButtonDefaults.shapes()) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Article,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(MR.string.feed_compose_article))
        }
        DropdownMenuPopup(expanded = open && enabled, onDismissRequest = { open = false }) {
            DropdownMenuGroup(
                shapes = MenuDefaults.groupShape(0, 1),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = stringResource(MR.string.feed_compose_article_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                DropdownMenuItem(
                    onClick = {
                        open = false
                        uriHandler.openUrl(JournalNewArticleUrl)
                    },
                    text = { Text(stringResource(MR.string.feed_compose_article_journal)) },
                    shape = MenuDefaults.itemShape(0, 1).shape,
                    leadingIcon = { Icon(Icons.Outlined.EditNote, contentDescription = null) },
                    trailingContent = {
                        Icon(
                            Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = stringResource(MR.string.feed_compose_article_opens_browser),
                        )
                    },
                    supportingText = {
                        Text(
                            stringResource(MR.string.feed_compose_article_journal_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun AttachmentThumbnailRow(
    attachments: List<AttachmentPendingFile>,
    enabled: Boolean,
    onRemove: (Uuid) -> Unit,
) {
    val imageLoader: ImageLoader = koinInject()
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(attachments, key = { it.attachmentId }) { attachment ->
            Box(modifier = Modifier.size(132.dp)) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.align(Alignment.BottomStart).size(120.dp),
                ) {
                    if (attachment is AttachmentPendingFile.File) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                        ) {
                            Icon(
                                imageVector = if (attachment.sourceContentType == "application/pdf") Icons.Outlined.PictureAsPdf
                                else Icons.AutoMirrored.Outlined.InsertDriveFile,
                                contentDescription = null,
                            )
                            Text(
                                text = attachment.file.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else AsyncImage(
                        imageLoader = imageLoader,
                        model = when (attachment) {
                            is AttachmentPendingFile.FileImage -> attachment.file
                            is AttachmentPendingFile.FileVideo -> attachment.thumbnailBytes
                            else -> null
                        },
                        contentDescription = stringResource(
                            if (attachment is AttachmentPendingFile.FileVideo) MR.string.feed_compose_attachment_video
                            else MR.string.feed_compose_attachment_image,
                        ),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                if (enabled) {
                    IconButton(
                        onClick = { onRemove(attachment.attachmentId) },
                        modifier = Modifier.align(Alignment.TopEnd).size(32.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.surface),
                            modifier = Modifier.size(26.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(MR.string.feed_compose_remove_attachment),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PostButton(state: PostComposeUiState, onPost: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = { if (!state.isPosting) onPost() },
        enabled = state.canPost || state.isPosting,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier,
    ) {
        if (state.isPosting) {
            LoadingIndicator(modifier = Modifier.size(20.dp), color = LocalContentColor.current)
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(MR.string.feed_compose_posting))
        } else {
            Text(stringResource(MR.string.feed_compose_post))
        }
    }
}

internal fun PlatformFile.toPendingMedia(
    canReadVideo: (String) -> Boolean = VideoCompressionService::canRead,
): AttachmentPendingFile {
    val type = contentType()
    return when {
        canReadVideo(type) -> AttachmentPendingFile.FileVideo(Uuid.generateV7(), this, sourceContentType = type)
        type == "application/pdf" || type.startsWith("video/") -> AttachmentPendingFile.File(Uuid.generateV7(), this, sourceContentType = type)
        else -> AttachmentPendingFile.FileImage(Uuid.generateV7(), this, sourceContentType = type)
    }
}
