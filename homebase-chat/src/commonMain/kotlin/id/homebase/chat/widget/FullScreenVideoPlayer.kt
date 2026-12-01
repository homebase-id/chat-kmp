package id.homebase.chat.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.homebase.api.client.KeyHeader
import id.homebase.api.image.toImageBitmap
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.widget.video.LocalVideoPlayerSurface
import id.homebase.chat.widget.video.TrimmableVideoPlayerSurface
import id.homebase.chat.widget.video.VideoPlayerSurface
import id.homebase.chat.widget.video.nativeVideoControlsOwnTopCorners
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.resources.MR
import id.homebase.resources.chat_message_play_video
import id.homebase.resources.cd_pause_video
import id.homebase.resources.chat_message_video_thumbnail
import id.homebase.resources.chat_options
import id.homebase.resources.menu_back
import id.homebase.resources.upload_done
import id.homebase.resources.upload_preparing
import id.homebase.resources.upload_finalizing
import id.homebase.resources.upload_sending
import id.homebase.resources.upload_step_percent
import id.homebase.resources.upload_uploading
import org.jetbrains.compose.resources.stringResource

@Composable
fun FullScreenVideoPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    onDismiss: () -> Unit,
    // Null when the host cannot save — the overflow menu is then absent rather than
    // present-but-dead (Save is its only item).
    onSave: (() -> Unit)? = null,
    isDownloading: Boolean = false,
    modifier: Modifier = Modifier,
    uploadStatus: UploadStatus? = null,
    extraActions: @Composable () -> Unit = {},
    menuItems: List<ViewerMenuItem> = emptyList(),
) {
    var isPlaying by remember(data) { mutableStateOf(true) }
    var progress by remember(data) { mutableFloatStateOf(0f) }

    val payloadIv = remember(data.payload.iv) {
        data.payload.iv?.bytes
    }
    val isLocalPlayback = data.localFilePath != null

    val localVideoContextStore = org.koin.compose.koinInject<LocalAttachmentContextStore>()
    val localCtx = data.uploadMessageId?.let {
        localVideoContextStore.get(it, data.payloadKey) as? LocalAttachmentContext.Video
    }

    val topBar = @Composable { barModifier: Modifier ->
        FullScreenVideoTopBar(
            onDismiss = onDismiss,
            onSave = onSave.takeIf { !isLocalPlayback },
            isDownloading = isDownloading,
            uploadStatus = uploadStatus,
            extraActions = extraActions,
            menuItems = menuItems,
            modifier = barModifier,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (nativeVideoControlsOwnTopCorners) topBar(Modifier)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // Video player surface - prefer local file when available, and clip to the
            // sender-chosen trim range so the bubble matches what the receiver gets.
            if (isLocalPlayback) {
                // data.localFilePath is smart-cast to non-null here via isLocalPlayback,
                // so localPath is inferred as String. No explicit null check needed.
                val localPath = data.localFilePath
                val hasTrim = localCtx != null &&
                    (localCtx.trimStartMs != null || localCtx.trimEndMs != null)
                val clipDuration = localCtx?.durationMs ?: 0L
                if (hasTrim && clipDuration > 0L) {
                    val clipStart = localCtx.trimStartMs ?: 0L
                    val clipEnd = localCtx.trimEndMs ?: clipDuration
                    val pauseDescription = stringResource(MR.string.cd_pause_video)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("fullScreenVideoTap")
                            .semantics { contentDescription = pauseDescription }
                            .clickable(interactionSource = null, indication = null) { isPlaying = !isPlaying },
                    ) {
                        TrimmableVideoPlayerSurface(
                            filePath = localPath,
                            clipStartMs = clipStart,
                            clipEndMs = clipEnd,
                            isPlaying = isPlaying,
                            seekRequestMs = null,
                            onPositionMs = { /* no-op; bubble has no scrubber */ },
                            modifier = Modifier.fillMaxSize(),
                            hideWhenPaused = true,
                        )
                        if (!isPlaying) {
                            val localBitmap = localCtx.thumbnailBytes.takeIf { it.isNotEmpty() }?.let { bytes ->
                                remember(bytes) { bytes.toImageBitmap() }
                            }
                            if (localBitmap != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = localBitmap,
                                    contentDescription = stringResource(MR.string.chat_message_video_thumbnail),
                                    modifier = Modifier.fillMaxSize().testTag("fullScreenVideoPoster"),
                                    contentScale = ContentScale.Fit,
                                )
                            } else if (payloadIv != null || !data.isEncrypted) {
                                val imageData = remember(
                                    data.driveId,
                                    data.fileId,
                                    data.payloadKey,
                                    data.payload.lastModified,
                                    data.peer,
                                    payloadIv,
                                    data.keyHeader.aesKey,
                                ) {
                                    HomebaseImageData.from(
                                        driveId = data.driveId,
                                        fileId = data.fileId,
                                        descriptor = data.payload,
                                        availableThumbSizes = emptyList(),
                                        isEncrypted = payloadIv != null,
                                        keyHeader = payloadIv
                                            ?.let { KeyHeader(iv = it, aesKey = data.keyHeader.aesKey) }
                                            ?: KeyHeader.empty(),
                                        peer = data.peer,
                                    )
                                }
                                HomebaseImage(
                                    imageData = imageData,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit,
                                    contentDescription = stringResource(MR.string.chat_message_video_thumbnail),
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.PlayCircle,
                                contentDescription = stringResource(MR.string.chat_message_play_video),
                                modifier = Modifier
                                    .size(72.dp)
                                    .align(Alignment.Center)
                                    .testTag("fullScreenVideoPlay")
                                    .clickable { isPlaying = true },
                                tint = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    }
                } else {
                    LocalVideoPlayerSurface(
                        filePath = data.localFilePath,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                VideoPlayerSurface(
                    data = data,
                    modifier = Modifier.fillMaxSize(),
                    onProgress = { progress = it },
                )
            }

            // Download/playback progress (only for server-based playback)
            if (!isLocalPlayback && progress < 1f) {
                val progressString = "${(progress * 100).toInt()}%"
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .align(Alignment.Center),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.3f),
                    )
                    Text(
                        text = progressString,
                        color = Color.White,
                        fontSize = 12.sp,
                    )
                }
            }

            if (!nativeVideoControlsOwnTopCorners) topBar(Modifier.align(Alignment.TopStart))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullScreenVideoTopBar(
    onDismiss: () -> Unit,
    onSave: (() -> Unit)?,
    isDownloading: Boolean,
    uploadStatus: UploadStatus?,
    extraActions: @Composable () -> Unit,
    menuItems: List<ViewerMenuItem>,
    modifier: Modifier = Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }
    TopAppBar(
        modifier = modifier,
        title = {},
        navigationIcon = {
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(MR.string.menu_back),
                    tint = Color.White
                )
            }
        },
        actions = {
            CompositionLocalProvider(LocalContentColor provides Color.White) { extraActions() }
            if (isDownloading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(16.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
            }
            if (uploadStatus != null) {
                val statusText = when (uploadStatus) {
                    UploadStatus.Preparing -> stringResource(MR.string.upload_preparing)
                    is UploadStatus.Processing -> uploadStatus.phase.uploadLabel().let { label ->
                        if (uploadStatus.progress > 0f) stringResource(MR.string.upload_step_percent, label, (uploadStatus.progress * 100).toInt()) else label
                    }
                    UploadStatus.Sending -> stringResource(MR.string.upload_sending)
                    is UploadStatus.Uploading -> if (uploadStatus.progress >= 1f) {
                        stringResource(MR.string.upload_finalizing)
                    } else {
                        stringResource(MR.string.upload_step_percent, stringResource(MR.string.upload_uploading), (uploadStatus.progress * 100).toInt())
                    }
                    UploadStatus.Completed -> stringResource(MR.string.upload_done)
                }
                Text(
                    text = statusText,
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            if (onSave != null || menuItems.isNotEmpty()) {
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(MR.string.chat_options),
                            tint = Color.White
                        )
                    }
                    FullScreenMediaMenu(
                        showMenu = showMenu,
                        dismissMenu = { showMenu = false },
                        hostItems = menuItems,
                        onSave = onSave?.let { save ->
                            {
                                showMenu = false
                                save()
                            }
                        },
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
    )
}
