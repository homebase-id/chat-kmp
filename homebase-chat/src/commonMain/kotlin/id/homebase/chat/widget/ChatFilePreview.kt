package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.preview.FilePreviewContent
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.PreviewFailed
import id.homebase.chat.widget.preview.PreviewFile
import id.homebase.core.media.MediaPager
import id.homebase.core.media.pagerArrowKeys
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.assets.MessageForward
import id.homebase.core.ui.stableSystemBarsPadding
import id.homebase.core.util.supportsHoverActions
import id.homebase.core.widget.PageArrows
import id.homebase.resources.MR
import id.homebase.resources.chat_message_download_file
import id.homebase.resources.chat_message_forward
import id.homebase.resources.chat_moment_sharing
import id.homebase.resources.file_preview_not_loaded
import id.homebase.resources.file_preview_position
import id.homebase.resources.menu_back
import id.homebase.resources.share
import org.jetbrains.compose.resources.stringResource

/**
 * Fullscreen preview of a chat message's documents: [FullScreenMediaViewer]'s chrome (a name + date top bar that a tap
 * toggles, back-arrow to dismiss) around the shared [FilePreviewContent], a page to each file. [filePath] is a file's
 * already-decrypted local copy; null while it's still decrypting → spinner. [onReached] is told each file the viewer comes
 * to rest on, the first one included: a file only swiped past is never asked for.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatFilePreview(
    data: FullScreenOverlay.FilePreviewData,
    filePath: (payloadKey: String) -> String?,
    isDownloading: (payloadKey: String) -> Boolean,
    onDownload: (payloadKey: String) -> Unit,
    onDismiss: () -> Unit,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    modifier: Modifier = Modifier,
    onReached: (payloadKey: String) -> Unit = {},
    canShare: (payloadKey: String) -> Boolean = { false },
    isSharing: (payloadKey: String) -> Boolean = { false },
    onShare: (payloadKey: String) -> Unit = {},
    onForward: (() -> Unit)? = null,
) {
    val files = data.files
    val pagerState = rememberPagerState(files.indexOfFirst { it.payloadKey == data.reachedKey }.coerceAtLeast(0)) { files.size }
    val current = files[pagerState.currentPage]
    var showUI by remember { mutableStateOf(true) }
    val zoomedPages = remember { mutableStateSetOf<Int>() }

    val closing = animatedVisibilityScope?.transition?.targetState == EnterExitState.PostExit
    val backdrop = viewerBackdrop(showUI, barsMayHide = !closing, onBarsRevealed = { showUI = true })
    val systemBars = stableSystemBarsPadding()
    val direction = LocalLayoutDirection.current

    val focusRequester = remember { FocusRequester() }
    val currentOnReached by rememberUpdatedState(onReached)
    LaunchedEffect(pagerState.settledPage) {
        // Again on each page: a click into a text takes the focus, and leaves with the page it was on.
        focusRequester.requestFocus()
        currentOnReached(files[pagerState.settledPage].payloadKey)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdrop)
            .focusRequester(focusRequester)
            .pagerArrowKeys(pagerState)
            .focusTarget(),
    ) {
        MediaPager(
            pageCount = files.size,
            state = pagerState,
            userScrollEnabled = pagerState.settledPage !in zoomedPages,
            // A lone file gets no pager.
            nested = true,
        ) { page ->
            val file = files[page]
            val path = filePath(file.payloadKey)
            DisposableEffect(page, path) { onDispose { zoomedPages -= page } }
            FilePage(
                file = file,
                path = path,
                fetchFailed = file.payloadKey in data.failedKeys,
                isSettled = page == pagerState.settledPage,
                backdrop = backdrop,
                contentPadding = PaddingValues(
                    start = systemBars.calculateStartPadding(direction),
                    top = systemBars.calculateTopPadding() + 64.dp,
                    end = systemBars.calculateEndPadding(direction),
                    bottom = systemBars.calculateBottomPadding(),
                ),
                onTap = { showUI = !showUI },
                onFailed = { showUI = true },
                onRetry = { onReached(file.payloadKey) },
                onZoomedChanged = { zoomed -> if (zoomed) zoomedPages += page else zoomedPages -= page },
            )
        }

        PageArrows(pagerState, visible = { showUI && supportsHoverActions() })

        AnimatedVisibility(
            visible = showUI,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically(),
        ) {
            TopAppBar(
                title = {
                    val position = if (files.size > 1) stringResource(MR.string.file_preview_position, pagerState.currentPage + 1, files.size) else null
                    ViewerTitle(current.name, data.userDate, position)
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
                    if (canShare(current.payloadKey)) {
                        BusyIconButton(
                            icon = Icons.Default.Share,
                            label = stringResource(MR.string.share),
                            busy = isSharing(current.payloadKey),
                            busyLabel = stringResource(MR.string.chat_moment_sharing),
                            onClick = { onShare(current.payloadKey) },
                        )
                    }
                    if (onForward != null) {
                        IconButton(onClick = onForward) {
                            Icon(HomebaseIcons.MessageForward, contentDescription = stringResource(MR.string.chat_message_forward))
                        }
                    }
                    val downloadLabel = stringResource(MR.string.chat_message_download_file)
                    BusyIconButton(
                        icon = Icons.Default.Download,
                        label = downloadLabel,
                        busy = isDownloading(current.payloadKey),
                        busyLabel = downloadLabel,
                        onClick = { onDownload(current.payloadKey) },
                    )
                },
            )
        }
    }
}

@Composable
private fun BusyIconButton(icon: ImageVector, label: String, busy: Boolean, busyLabel: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = !busy) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = busyLabel }, strokeWidth = 2.dp)
        } else {
            Icon(icon, contentDescription = label)
        }
    }
}

@Composable
private fun FilePage(
    file: PreviewFile,
    path: String?,
    fetchFailed: Boolean,
    isSettled: Boolean,
    backdrop: Color,
    contentPadding: PaddingValues,
    onTap: () -> Unit,
    onFailed: () -> Unit,
    onRetry: () -> Unit,
    onZoomedChanged: (Boolean) -> Unit,
) {
    var unreadable by remember(path) { mutableStateOf(false) }
    val failed = fetchFailed || unreadable
    val currentOnFailed by rememberUpdatedState(onFailed)
    val currentOnTap by rememberUpdatedState(onTap)
    LaunchedEffect(failed, isSettled) { if (failed && isSettled) currentOnFailed() }

    val pageBackdrop = when (file.kind) {
        FilePreviewKind.Pdf, FilePreviewKind.Image, FilePreviewKind.Video -> if (failed) MaterialTheme.colorScheme.surface else backdrop
        // Their text is in theme colours, unreadable on black in the light theme.
        FilePreviewKind.Text, FilePreviewKind.Markdown, FilePreviewKind.Docx -> MaterialTheme.colorScheme.surface
    }
    val direction = LocalLayoutDirection.current
    Box(Modifier.fillMaxSize().background(pageBackdrop), contentAlignment = Alignment.Center) {
        if (failed) {
            if (fetchFailed) PreviewFailed(stringResource(MR.string.file_preview_not_loaded), onRetry) else PreviewFailed()
        } else if (path == null) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { currentOnTap() } }, contentAlignment = Alignment.Center) {
                // A neighbour composed off screen would animate for as long as this page is read.
                if (isSettled) CircularProgressIndicator()
            }
        } else {
            FilePreviewContent(
                path = path,
                name = file.name,
                kind = file.kind,
                modifier = Modifier.padding(start = contentPadding.calculateStartPadding(direction), end = contentPadding.calculateEndPadding(direction)),
                onTap = onTap,
                onFailed = { unreadable = true },
                contentPadding = PaddingValues(top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding()),
                backdrop = pageBackdrop,
                onZoomedChanged = onZoomedChanged,
            )
        }
    }
}
