package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.chat.widget.preview.FilePreviewContent
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.PreviewFailed
import id.homebase.core.ui.stableSystemBarsPadding
import id.homebase.core.util.formatTimestamp
import id.homebase.resources.MR
import id.homebase.resources.chat_message_download_file
import id.homebase.resources.menu_back
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

/**
 * Fullscreen preview of a chat file attachment: [FullScreenMediaViewer]'s chrome (a name + date top bar that a tap
 * toggles, back-arrow to dismiss) around the shared [FilePreviewContent]. [filePath] is the already-decrypted
 * local file from the DecryptFile path; null while it's still decrypting → spinner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatFilePreview(
    title: String,
    kind: FilePreviewKind,
    userDate: Instant,
    filePath: String?,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    modifier: Modifier = Modifier,
) {
    var showUI by remember { mutableStateOf(true) }
    var failed by remember(filePath) { mutableStateOf(false) }

    val closing = animatedVisibilityScope?.transition?.targetState == EnterExitState.PostExit
    val immersive = viewerBackdrop(showUI, barsMayHide = !closing, onBarsRevealed = { showUI = true })
    val backdrop = when (kind) {
        FilePreviewKind.Pdf, FilePreviewKind.Image, FilePreviewKind.Video -> immersive
        // Their text is in theme colours, unreadable on black in the light theme.
        FilePreviewKind.Text, FilePreviewKind.Markdown, FilePreviewKind.Docx -> MaterialTheme.colorScheme.surface
    }
    val systemBars = stableSystemBarsPadding()
    val direction = LocalLayoutDirection.current

    Box(
        modifier = modifier.fillMaxSize().background(backdrop),
    ) {
        if (failed) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { PreviewFailed() }
        } else if (filePath == null) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else {
            FilePreviewContent(
                path = filePath,
                name = title,
                kind = kind,
                modifier = Modifier.padding(start = systemBars.calculateStartPadding(direction), end = systemBars.calculateEndPadding(direction)),
                onTap = { showUI = !showUI },
                onFailed = {
                    failed = true
                    showUI = true
                },
                contentPadding = PaddingValues(
                    top = systemBars.calculateTopPadding() + 64.dp,
                    bottom = systemBars.calculateBottomPadding(),
                ),
                backdrop = backdrop,
            )
        }

        AnimatedVisibility(
            visible = showUI,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically(),
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = formatTimestamp(userDate),
                            style = MaterialTheme.typography.labelMedium,
                        )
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
                    IconButton(onClick = onDownload, enabled = !isDownloading) {
                        if (isDownloading) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = stringResource(MR.string.chat_message_download_file),
                            )
                        }
                    }
                },
            )
        }
    }
}
