package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.uprightAspect
import id.homebase.api.image.toImageBitmap
import id.homebase.api.video.isHlsVideo
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.collectContext
import id.homebase.chat.widget.video.LocalVideoPlayerSurface
import id.homebase.chat.widget.video.TrimmableVideoPlayerSurface
import id.homebase.chat.widget.video.VideoCenterTransport
import id.homebase.chat.widget.video.VideoLoadingRing
import id.homebase.chat.widget.video.VideoControlsStyle
import id.homebase.chat.widget.video.VideoPlayback
import id.homebase.chat.widget.video.VideoPlaybackControls
import id.homebase.chat.widget.video.VideoPlaybackDriver
import id.homebase.chat.widget.video.VideoPlayerSurface
import id.homebase.chat.widget.video.VideoPreloadEffect
import id.homebase.chat.widget.video.toVideoData
import id.homebase.chat.widget.video.platformVideoControlsStyle
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.mediaSharedKey
import id.homebase.core.media.isPlainKeyUp
import id.homebase.core.media.subsample.FlightStandIn
import id.homebase.core.media.subsample.landed
import id.homebase.resources.MR
import id.homebase.resources.cd_pause_video
import id.homebase.resources.cd_toggle_video_controls
import id.homebase.resources.chat_message_forward
import id.homebase.resources.chat_message_play_video
import id.homebase.resources.chat_message_video_thumbnail
import id.homebase.resources.chat_options
import id.homebase.resources.menu_back
import id.homebase.resources.share
import id.homebase.resources.upload_done
import id.homebase.resources.upload_finalizing
import id.homebase.resources.upload_preparing
import id.homebase.resources.upload_sending
import id.homebase.resources.upload_step_percent
import id.homebase.resources.upload_uploading
import id.homebase.resources.upload_percent
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.time.Instant

/** On web the browser's `<video>` draws its own controls, so the chrome sits around it rather than over it. */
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
    onShare: (() -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    actions: List<ViewerAction> = emptyList(),
    style: VideoControlsStyle? = platformVideoControlsStyle,
    // The bubble's thumbnail grows into the player, as images do.
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    // A host drawing in the player's place while it flies reads it, to match the backdrop.
    // Starts hidden, except on web, whose <video> draws its own controls and has no tap to show ours.
    showUIState: MutableState<Boolean> = remember(data) { mutableStateOf(style == null) },
    // Over a remote video until its first frame or its failure.
    poster: @Composable () -> Unit = { VideoStillOf(data) },
    // Titled with the video's day and time rather than a name (Photos).
    titledByDay: Boolean = false,
    // False while the keys belong elsewhere, as to a text field in Photos' info panel; turning true hands them over.
    takesKeys: Boolean = true,
) {
    var showUI by showUIState
    val playback = remember(data) { VideoPlayback() }
    var downloadProgress by remember(data) { mutableStateOf(0f) }
    val isLocalPlayback = data.localFilePath != null
    var posterDone by remember(data) { mutableStateOf(isLocalPlayback) }
    var failed by remember(data) { mutableStateOf(false) }
    if (style != null) {
        key(data) {
            ChromeWhenStopped(
                playing = playback.isPlaying,
                failed = failed,
                busy = isDownloading || (uploadStatus != null && uploadStatus !is UploadStatus.Completed),
            ) { showUI = true }
        }
    }

    VideoViewerLayout(
        caption = data.caption,
        style = style,
        playback = playback,
        showUI = showUI,
        onToggleUI = { showUI = !showUI },
        // Held full until the first frame, so the ring doesn't turn into a spinner in between.
        downloadProgress = downloadProgress.takeIf { !isLocalPlayback && (it < 1f || !posterDone) },
        failed = failed,
        starting = !posterDone && !failed,
        // Not while it closes: the screen coming back asks for the focus under the fading viewer.
        takesKeys = takesKeys && animatedVisibilityScope?.transition?.targetState != EnterExitState.PostExit,
        onShare = onShare,
        onForward = onForward,
        actions = actions,
        modifier = modifier,
        topBar = { barModifier ->
            FullScreenVideoTopBar(
                title = data.title,
                userDate = data.userDate,
                titledByDay = titledByDay,
                onDismiss = onDismiss,
                onSave = onSave.takeIf { !isLocalPlayback },
                isDownloading = isDownloading,
                uploadStatus = uploadStatus,
                extraActions = extraActions,
                menuItems = menuItems,
                modifier = barModifier,
            )
        },
        video = { videoModifier ->
            // A native video view can't follow a flight, so the player mounts once the stand-in lands.
            val landed = animatedVisibilityScope?.transition?.landed ?: true
            val opening = animatedVisibilityScope?.transition?.targetState == EnterExitState.Visible
            // HLS only: the player waits on the preloader's segments, but would stream a preloading MP4 a second time.
            if (!landed && opening && !isLocalPlayback && data.payload.isHlsVideo) {
                VideoPreloadEffect(remember(data) { data.toVideoData() }, onProgress = { downloadProgress = it })
            }
            Box(videoModifier) {
                if (sharedTransitionScope != null && animatedVisibilityScope != null) {
                    val aspect = remember(data) { data.payload.uprightAspect() }
                    FlightStandIn(aspect, mediaSharedKey(data.fileId, data.payloadKey), sharedTransitionScope, animatedVisibilityScope, shows = !landed) { VideoFlightStill(data) }
                }
                if (landed) {
                    VideoContent(
                        data = data,
                        playback = playback.takeIf { style != null },
                        onDownloadProgress = { downloadProgress = it },
                        onPlayerDone = { posterDone = true },
                        onFailed = {
                            posterDone = true
                            failed = true
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!posterDone) poster()
                }
            }
        },
    )
}

/** The viewer's layout around any [video], so the chrome can be tested without a player. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun VideoViewerLayout(
    caption: String,
    style: VideoControlsStyle?,
    playback: VideoPlayback,
    showUI: Boolean,
    onToggleUI: () -> Unit,
    downloadProgress: Float?,
    onShare: (() -> Unit)?,
    onForward: (() -> Unit)?,
    topBar: @Composable (Modifier) -> Unit,
    actions: List<ViewerAction> = emptyList(),
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    failed: Boolean = false,
    starting: Boolean = false,
    takesKeys: Boolean = true,
) {
    val backdrop = viewerBackdrop(showUI)
    val toggleUI by rememberUpdatedState(onToggleUI)
    var height by remember { mutableIntStateOf(0) }
    var topBarHeight by remember { mutableIntStateOf(0) }
    var bottomBarHeight by remember { mutableIntStateOf(0) }
    var transportHeight by remember { mutableIntStateOf(0) }
    val keys = remember { ViewerKeys() }
    Box(
        modifier.fillMaxSize().onSizeChanged { height = it.height }.background(backdrop).testTag("fullScreenVideo")
            // Web's <video> takes its own keys.
            .then(if (style == null) Modifier else Modifier.viewerKeys(keys, playback, failed)),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (showUI) MaterialTheme.colorScheme.onSurface else Color.White) {
            if (style == null) {
                // The browser's <video> sits above the page, so nothing may be drawn over it.
                Column(Modifier.fillMaxSize()) {
                    topBar(Modifier)
                    video(Modifier.weight(1f).fillMaxWidth())
                    BottomBar(caption, onShare, onForward, actions, controls = null)
                }
                if (downloadProgress != null) {
                    DownloadProgress(downloadProgress, Modifier.align(Alignment.Center))
                } else if (playback.isBuffering) {
                    LoadingIndicator(Modifier.align(Alignment.Center).testTag("videoBuffering"))
                }
            } else {
                // On opening, and when the host hands them over. Never taken from whatever else has them: a call screen may.
                LaunchedEffect(takesKeys) { if (takesKeys) keys.requester.requestFocus() }
                // And back from a control of its own that held them and leaves with the chrome or a failure.
                val controlLeaves = remember(showUI, failed) { keys.held }
                LaunchedEffect(showUI, failed) { if (controlLeaves) keys.requester.requestFocus() }
                val toggleLabel = stringResource(MR.string.cd_toggle_video_controls)
                video(
                    Modifier.fillMaxSize()
                        .semantics { onClick(label = toggleLabel) { toggleUI(); true } }
                        .pointerInput(Unit) { detectTapGestures(onTap = { toggleUI() }) },
                )
                AnimatedVisibility(
                    visible = showUI,
                    modifier = Modifier.align(Alignment.TopCenter).onSizeChanged { topBarHeight = it.height },
                    enter = fadeIn() + slideInVertically(),
                    exit = fadeOut() + slideOutVertically(),
                ) { topBar(Modifier) }
                AnimatedVisibility(
                    visible = showUI,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomBarHeight = it.height },
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                ) {
                    BottomBar(caption, onShare, onForward, actions) { leading, trailing ->
                        VideoPlaybackControls(playback, style, leading = leading, trailing = trailing)
                    }
                }
                val clear = Modifier.align(Alignment.Center).offset { IntOffset(0, clearOfBars(height, topBarHeight, bottomBarHeight, transportHeight)) }
                AnimatedVisibility(
                    visible = showUI && !failed,
                    modifier = clear.onSizeChanged { transportHeight = it.height },
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) { VideoCenterTransport(playback, style, downloadProgress, starting = starting) }
                AnimatedVisibility(
                    visible = !showUI && !failed && (downloadProgress != null || playback.isBuffering || starting),
                    modifier = Modifier.align(Alignment.Center),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) { VideoLoadingRing(downloadProgress ?: 1f.takeIf { !playback.isBuffering }) }
            }
        }
    }
}

/** Whether the viewer or a control in it has the keyboard focus. Not state: only the effects above read it, once each. */
private class ViewerKeys {
    val requester = FocusRequester()
    var held = false
}

// Arrows are left to a pager around the viewer. Not focusable(): on focus that would scroll the pager.
private fun Modifier.viewerKeys(keys: ViewerKeys, playback: VideoPlayback, failed: Boolean) = this
    .onFocusChanged { keys.held = it.hasFocus }
    .focusRequester(keys.requester)
    .onKeyEvent { event ->
        // KeyUp: a focused button acts on Space itself and consumes it first.
        if (failed || event.key != Key.Spacebar || !event.isPlainKeyUp()) return@onKeyEvent false
        playback.togglePlay()
        true
    }
    .focusTarget()

/** How far the centred transport moves from the middle to stay clear of the bars, which on a short screen reach past it. */
internal fun clearOfBars(height: Int, topBar: Int, bottomBar: Int, transport: Int): Int {
    val middle = height / 2
    val highest = topBar + transport / 2
    val lowest = height - bottomBar - transport / 2
    val centre = if (highest > lowest) (highest + lowest) / 2 else middle.coerceIn(highest, lowest)
    return centre - middle
}

/**
 * The chrome starts hidden. It comes back when playback stops after playing, so a still frame has controls; on a
 * failure, which needs its way back; and when an upload or save starts ([busy]), whose progress it shows.
 */
@Composable
internal fun ChromeWhenStopped(playing: Boolean, failed: Boolean, busy: Boolean, onShow: () -> Unit) {
    val show by rememberUpdatedState(onShow)
    var played by remember { mutableStateOf(false) }
    LaunchedEffect(playing) { if (playing) played = true else if (played) show() }
    LaunchedEffect(failed) { if (failed) show() }
    LaunchedEffect(busy) { if (busy) show() }
}

@Composable
private fun BottomBar(
    caption: String,
    onShare: (() -> Unit)?,
    onForward: (() -> Unit)?,
    actions: List<ViewerAction>,
    controls: (@Composable (leading: (@Composable () -> Unit)?, trailing: (@Composable () -> Unit)?) -> Unit)?,
) {
    val share = @Composable {
        if (onShare != null) {
            IconButton(onClick = onShare, modifier = Modifier.testTag("videoShare")) {
                Icon(Icons.Default.Share, contentDescription = stringResource(MR.string.share))
            }
        }
    }
    val forward = @Composable {
        if (onForward != null) {
            IconButton(onClick = onForward, modifier = Modifier.testTag("videoForward")) {
                Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = stringResource(MR.string.chat_message_forward))
            }
        }
    }
    if (controls == null && caption.isBlank() && onShare == null && onForward == null && actions.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val maxCaptionHeight = (maxHeight * 0.15f).coerceAtLeast(60.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                // A tap between the buttons must not reach the video and hide the chrome.
                .pointerInput(Unit) { detectTapGestures { } }
                .navigationBarsPadding()
                .padding(top = 8.dp),
        ) {
            if (caption.isNotBlank()) {
                ChatMarkdown(
                    content = caption,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                        .heightIn(max = maxCaptionHeight)
                        .verticalScroll(rememberScrollState())
                        .testTag("videoCaption"),
                )
            }
            if (controls != null) {
                controls(share.takeIf { onShare != null }, forward.takeIf { onForward != null })
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    share()
                    forward()
                }
            }
            if (actions.isNotEmpty()) ViewerActionBar(actions, Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloadProgress(progress: Float, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        LoadingIndicator(progress = { progress }, modifier = Modifier.size(72.dp))
        Text(
            text = stringResource(MR.string.upload_percent, (progress * 100).toInt()),
            style = MaterialTheme.typography.labelMedium,
            color = LocalContentColor.current,
        )
    }
}

@Composable
private fun VideoStillOf(data: FullScreenOverlay.VideoPlayerData) {
    remember(data) { data.stillImageData() }?.let { imageData ->
        HomebaseImage(
            imageData = imageData,
            contentDescription = stringResource(MR.string.chat_message_video_thumbnail),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            // Under the download ring: a still that can't load leaves the backdrop, not a warning.
            error = {},
        )
    }
}

/** Cropped like its tile, which the stand-in starts as; a just-sent video's own thumbnail, having no uploaded one yet. */
@Composable
private fun VideoFlightStill(data: FullScreenOverlay.VideoPlayerData) {
    val localId = (data.uploadMessageId ?: data.messageId).takeIf { data.localFilePath != null }
    val local = localId?.let { koinInject<LocalAttachmentContextStore>().collectContext(it, data.payloadKey).value as? LocalAttachmentContext.Video }
    val bitmap = remember(local?.thumbnailBytes) { local?.thumbnailBytes?.toImageBitmap() }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        return
    }
    remember(data) { data.stillImageData() }?.let {
        HomebaseImage(imageData = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), error = {})
    }
}

// Decrypted with the payload's own IV; an encrypted payload without one has nothing to show yet.
internal fun FullScreenOverlay.VideoPlayerData.stillImageData(): HomebaseImageData? {
    if (isEncrypted && payload.iv == null) return null
    return HomebaseImageData.from(
        driveId = driveId,
        fileId = fileId,
        descriptor = payload,
        isEncrypted = isEncrypted,
        keyHeader = if (isEncrypted) payload.keyHeaderIn(keyHeader) else KeyHeader.empty(),
        peer = peer,
    )
}

/** The surface for [data]: the local file when there is one (trimmed to the sender's range), else the drive's copy. */
@Composable
private fun VideoContent(
    data: FullScreenOverlay.VideoPlayerData,
    playback: VideoPlayback?,
    onDownloadProgress: (Float) -> Unit,
    onPlayerDone: () -> Unit,
    onFailed: () -> Unit,
    modifier: Modifier,
) {
    val localStore = koinInject<LocalAttachmentContextStore>()
    val localCtx = data.uploadMessageId?.let { localStore.get(it, data.payloadKey) as? LocalAttachmentContext.Video }
    val localPath = data.localFilePath
    val clipDuration = localCtx?.durationMs ?: 0L
    val trimmed = localCtx != null && (localCtx.trimStartMs != null || localCtx.trimEndMs != null) && clipDuration > 0L
    when {
        localPath == null -> VideoPlayerSurface(
            data = data, modifier = modifier, onProgress = onDownloadProgress, playback = playback,
            onError = { onDownloadProgress(1f); onFailed() }, onFirstFrame = onPlayerDone,
        )
        trimmed && playback != null -> TrimmedClip(
            filePath = localPath,
            clipStartMs = localCtx.trimStartMs ?: 0L,
            clipEndMs = localCtx.trimEndMs ?: clipDuration,
            playback = playback,
            modifier = modifier,
        )
        trimmed -> PosterTrimmedClip(data, localCtx, localPath, modifier)
        else -> LocalVideoPlayerSurface(filePath = localPath, modifier = modifier, playback = playback)
    }
}

/** A sender-trimmed local clip, reported through [playback] relative to its own start. */
@Composable
private fun TrimmedClip(filePath: String, clipStartMs: Long, clipEndMs: Long, playback: VideoPlayback, modifier: Modifier) {
    var isPlaying by remember(filePath) { mutableStateOf(true) }
    // iOS's player starts at the file's 0:00, before the sender's cut.
    var seekRequestMs by remember(filePath) { mutableStateOf<Long?>(clipStartMs) }
    val driver = remember(filePath, clipStartMs, clipEndMs) {
        object : VideoPlaybackDriver {
            override fun play() { isPlaying = true }
            override fun pause() { isPlaying = false }
            override fun seekTo(positionMs: Long) {
                // At clipEnd the surfaces loop back and play.
                val target = (clipStartMs + positionMs).coerceAtMost(clipEndMs - 1)
                // ponytail: the surfaces seek only when the request changes, so a repeat is nudged 1 ms toward the clip's start; a request token if that ever shows.
                seekRequestMs = if (target == seekRequestMs) (if (target > clipStartMs) target - 1 else target + 1) else target
            }
        }
    }
    DisposableEffect(driver, playback) {
        playback.attach(driver)
        onDispose { playback.detach(driver) }
    }
    TrimmableVideoPlayerSurface(
        filePath = filePath,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        isPlaying = isPlaying,
        seekRequestMs = seekRequestMs,
        onPositionMs = { playback.publish(it - clipStartMs, clipEndMs - clipStartMs, isPlaying, isBuffering = false) },
        modifier = modifier,
    )
}

/** Web's trimmed clip: the `<video>` has no controls there, so a tap pauses it and shows the poster with a play button. */
@Composable
private fun PosterTrimmedClip(
    data: FullScreenOverlay.VideoPlayerData,
    localCtx: LocalAttachmentContext.Video,
    localPath: String,
    modifier: Modifier,
) {
    var isPlaying by remember(data) { mutableStateOf(true) }
    val clipDuration = localCtx.durationMs ?: 0L
    val pauseDescription = stringResource(MR.string.cd_pause_video)
    Box(
        modifier = modifier
            .testTag("fullScreenVideoTap")
            .semantics { contentDescription = pauseDescription }
            .clickable(interactionSource = null, indication = null) { isPlaying = !isPlaying },
    ) {
        TrimmableVideoPlayerSurface(
            filePath = localPath,
            clipStartMs = localCtx.trimStartMs ?: 0L,
            clipEndMs = localCtx.trimEndMs ?: clipDuration,
            isPlaying = isPlaying,
            seekRequestMs = null,
            onPositionMs = {},
            modifier = Modifier.fillMaxSize(),
            hideWhenPaused = true,
        )
        if (!isPlaying) {
            val localBitmap = localCtx.thumbnailBytes.takeIf { it.isNotEmpty() }?.let { bytes ->
                remember(bytes) { bytes.toImageBitmap() }
            }
            if (localBitmap != null) {
                Image(
                    bitmap = localBitmap,
                    contentDescription = stringResource(MR.string.chat_message_video_thumbnail),
                    modifier = Modifier.fillMaxSize().testTag("fullScreenVideoPoster"),
                    contentScale = ContentScale.Fit,
                )
            } else {
                remember(data) { data.stillImageData() }?.let { imageData ->
                    HomebaseImage(
                        imageData = imageData,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        contentDescription = stringResource(MR.string.chat_message_video_thumbnail),
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.PlayCircle,
                contentDescription = stringResource(MR.string.chat_message_play_video),
                modifier = Modifier
                    .size(72.dp)
                    .align(Alignment.Center)
                    .testTag("fullScreenVideoPlay")
                    .clickable { isPlaying = true },
                tint = Color.White.copy(alpha = 0.85f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullScreenVideoTopBar(
    title: String,
    userDate: Instant?,
    titledByDay: Boolean,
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
        title = { ViewerTitle(title, userDate, titledByDay = titledByDay) },
        navigationIcon = {
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(MR.string.menu_back),
                )
            }
        },
        actions = {
            extraActions()
            if (isDownloading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(16.dp),
                    color = LocalContentColor.current,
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        ),
    )
}
