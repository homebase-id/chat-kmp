package id.homebase.chat.widget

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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material.icons.filled.Speed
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import id.homebase.api.client.drives.files.PayloadDescriptor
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
import id.homebase.chat.widget.video.VideoErrorMessage
import id.homebase.chat.widget.video.VideoFailure
import id.homebase.chat.widget.video.VideoPlayback
import id.homebase.chat.widget.video.VideoPlayDisc
import id.homebase.chat.widget.video.VideoPlaybackControls
import id.homebase.chat.widget.video.VideoPlaybackDriver
import id.homebase.chat.widget.video.VideoPlayerSurface
import id.homebase.chat.widget.video.VideoPreloadEffect
import id.homebase.chat.widget.video.toVideoData
import id.homebase.chat.widget.video.platformVideoControlsStyle
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.mediaSharedKey
import id.homebase.core.media.subsample.FlightStandIn
import id.homebase.core.media.subsample.landed
import id.homebase.core.ui.OverPage
import id.homebase.core.ui.awaitUpWithinSlop
import id.homebase.resources.MR
import id.homebase.resources.cd_pause_video
import id.homebase.resources.cd_toggle_video_controls
import id.homebase.resources.chat_message_forward
import id.homebase.resources.chat_message_play_video
import id.homebase.resources.chat_message_video_thumbnail
import id.homebase.resources.chat_options
import id.homebase.resources.menu_back
import id.homebase.resources.share
import id.homebase.resources.upload_percent
import id.homebase.resources.video_normal_speed
import id.homebase.resources.video_slow_motion
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.time.Instant

/** On web the browser's `<video>` draws its own controls, so the chrome sits around it rather than over it. */
@Composable
fun FullScreenVideoPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    onDismiss: () -> Unit,
    // Null when the host cannot save: the item is then absent rather than present-but-dead.
    onSave: (() -> Unit)? = null,
    isDownloading: Boolean = false,
    modifier: Modifier = Modifier,
    uploadStatus: UploadStatus? = null,
    extraActions: @Composable () -> Unit = {},
    menuItems: List<ViewerMenuItem> = emptyList(),
    onNavigateToMessage: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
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
    // Over the video until its first frame or its failure.
    poster: (@Composable () -> Unit)? = null,
    // Titled with the video's day and time rather than a name (Photos).
    titledByDay: Boolean = false,
    // The message's other attachments, over the controls.
    rail: (@Composable () -> Unit)? = null,
) {
    var showUI by showUIState
    val playback = remember(data) { VideoPlayback() }
    var attempt by remember(data) { mutableIntStateOf(0) }
    var resumeAtMs by remember(data) { mutableLongStateOf(0L) }
    var downloadProgress by remember(data, attempt) { mutableStateOf(0f) }
    val isLocalPlayback = data.localFilePath != null
    var posterDone by remember(data, attempt) { mutableStateOf(false) }
    var failure by remember(data, attempt) { mutableStateOf<VideoFailure?>(null) }
    val failed = failure != null
    val landed = animatedVisibilityScope.landed
    val still = remember(data) { data.stillImageData() }
    // Without a still the stand-in would fly empty with the tile hidden: the tile stays, and the viewer fades in.
    val flies = sharedTransitionScope != null && animatedVisibilityScope != null && (still != null || data.localFilePath != null)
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
        barsWait = flies && !landed,
        onToggleUI = { showUI = !showUI },
        onShowUI = { showUI = true },
        // Held full until the first frame. Not while the viewer flies: the player mounts as it lands, and the ring's wait starts there.
        downloadProgress = downloadProgress.takeIf { !isLocalPlayback && (it < 1f || !posterDone) && (landed || style == null) },
        failed = failed,
        onShare = onShare,
        onForward = onForward,
        actions = actions,
        rail = rail,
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
                menuItems = menuItems + slowMotionItem(playback, enabled = playback.takesSpeed && !failed),
                onNavigateToMessage = onNavigateToMessage,
                onDelete = onDelete,
                modifier = barModifier,
            )
        },
        video = { videoModifier ->
            // A native video view can't follow a flight, so the player mounts once the stand-in lands.
            val opening = animatedVisibilityScope?.transition?.targetState == EnterExitState.Visible
            // HLS only: the player waits on the preloader's segments, but would stream a preloading MP4 a second time.
            if (!landed && opening && !isLocalPlayback && data.payload.isHlsVideo) {
                VideoPreloadEffect(remember(data) { data.toVideoData() }, onProgress = { downloadProgress = it })
            }
            Box(videoModifier) {
                val localThumbnail = localVideoThumbnail(data)
                if (flies) {
                    val aspect = remember(data) { data.payload.uprightAspect() }
                    FlightStandIn(aspect, mediaSharedKey(data.fileId, data.payloadKey), sharedTransitionScope, animatedVisibilityScope, shows = !landed) {
                        VideoFlightStill(still, localThumbnail)
                    }
                }
                if (landed) {
                    // A retry is a fresh surface: no player starts over in place.
                    key(attempt) {
                        VideoContent(
                            data = data,
                            playback = playback,
                            drawsControls = style != null,
                            onDownloadProgress = { downloadProgress = it },
                            onPlayerDone = { posterDone = true },
                            onFailed = {
                                posterDone = true
                                failure = it
                            },
                            onRetry = {
                                resumeAtMs = playback.positionMs
                                attempt++
                            },
                            startPositionMs = resumeAtMs,
                            still = still,
                            localThumbnail = localThumbnail,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (!posterDone || (style == null && OverPage.isOpen && !failed)) {
                        if (poster != null) poster() else VideoStillOf(still, localThumbnail)
                    }
                    // A remote surface draws its own failure; a local one leaves it to its caller.
                    if (isLocalPlayback) failure?.let { VideoErrorMessage(it, Modifier.align(Alignment.Center)) }
                }
            }
        },
    )
}

@Composable
private fun slowMotionItem(playback: VideoPlayback, enabled: Boolean): ViewerMenuItem = ViewerMenuItem(
    label = stringResource(if (playback.isSlow) MR.string.video_normal_speed else MR.string.video_slow_motion),
    icon = if (playback.isSlow) Icons.Default.Speed else Icons.Default.SlowMotionVideo,
    // Listed all the same, so the items under it don't move while the menu is open.
    enabled = enabled,
    onClick = playback::toggleSlowMotion,
)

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
    onShowUI: () -> Unit = {},
    // Not the browser's bars: they sit around the video.
    barsWait: Boolean = false,
    rail: (@Composable () -> Unit)? = null,
) {
    val backdrop = viewerBackdrop(showUI, onBarsRevealed = onShowUI)
    // A tap mid-flight would toggle bars that aren't there.
    val toggleUI by rememberUpdatedState({ if (!barsWait) onToggleUI() })
    var height by remember { mutableIntStateOf(0) }
    var topBarHeight by remember { mutableIntStateOf(0) }
    var bottomBarHeight by remember { mutableIntStateOf(0) }
    var transportHeight by remember { mutableIntStateOf(0) }
    Box(
        modifier.fillMaxSize().onSizeChanged { height = it.height }.background(backdrop).testTag("fullScreenVideo"),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (showUI) MaterialTheme.colorScheme.onSurface else Color.White) {
            // A ring only for a wait worth showing: a cached video starts, and a short stall ends, before it would appear.
            val ringProgress = if (waitedLong(playback, downloadProgress != null)) downloadProgress else null
            val stalled = waitedLong(playback, downloadProgress == null && playback.isBuffering)
            if (style == null) {
                // The browser's <video> sits above the page, so nothing may be drawn over it.
                Column(Modifier.fillMaxSize()) {
                    topBar(Modifier)
                    video(Modifier.weight(1f).fillMaxWidth())
                    BottomBar(caption, onShare, onForward, actions, rail, controls = null)
                }
                if (ringProgress != null) {
                    DownloadProgress(ringProgress, Modifier.align(Alignment.Center))
                } else if (stalled) {
                    LoadingIndicator(Modifier.align(Alignment.Center).testTag("videoBuffering"))
                }
            } else {
                val toggleLabel = stringResource(MR.string.cd_toggle_video_controls)
                video(
                    Modifier.fillMaxSize()
                        .semantics { onClick(label = toggleLabel) { toggleUI(); true } }
                        .pointerInput(Unit) {
                            // Not detectTapGestures: to it a swipe that ends on the video is a tap.
                            awaitEachGesture { if (awaitUpWithinSlop(awaitFirstDown()) != null) toggleUI() }
                        },
                )
                ViewerBar(visible = showUI, waiting = barsWait, modifier = Modifier.align(Alignment.TopCenter).onSizeChanged { topBarHeight = it.height }) {
                    topBar(Modifier)
                }
                ViewerBar(
                    visible = showUI,
                    waiting = barsWait,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomBarHeight = it.height },
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                ) {
                    BottomBar(caption, onShare, onForward, actions, rail) { leading, trailing ->
                        VideoPlaybackControls(playback, style, leading = leading, trailing = trailing)
                    }
                }
                val clear = Modifier.align(Alignment.Center).offset { IntOffset(0, clearOfBars(height, topBarHeight, bottomBarHeight, transportHeight)) }
                ViewerBar(
                    visible = showUI && !failed,
                    waiting = barsWait,
                    modifier = clear.onSizeChanged { transportHeight = it.height },
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    VideoCenterTransport(playback, style, ringProgress, buffering = stalled)
                }
                val loading = !showUI && !failed && (ringProgress != null || stalled)
                // What the ring showed last: it fades out as it was, not as the other ring.
                val lastRing = remember { mutableStateOf<Float?>(null) }
                if (loading) SideEffect { lastRing.value = ringProgress }
                ViewerBar(
                    visible = loading,
                    waiting = barsWait,
                    modifier = Modifier.align(Alignment.Center),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) { VideoLoadingRing(if (loading) ringProgress else lastRing.value) }
            }
        }
    }
}

private const val RING_AFTER_MS = 500L

/** True once [waiting] has lasted [RING_AFTER_MS] without a break, counted anew for each [video]. */
@Composable
private fun waitedLong(video: Any, waiting: Boolean): Boolean {
    var long by remember(video, waiting) { mutableStateOf(false) }
    LaunchedEffect(video, waiting) {
        if (waiting) {
            delay(RING_AFTER_MS)
            long = true
        }
    }
    return long
}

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
    rail: (@Composable () -> Unit)?,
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
    if (controls == null && caption.isBlank() && onShare == null && onForward == null && actions.isEmpty() && rail == null) return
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
            if (rail != null) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { rail() }
            if (controls != null) {
                controls(share.takeIf { onShare != null }, forward.takeIf { onForward != null })
            } else if (onShare != null || onForward != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    share()
                    forward()
                }
            }
            if (actions.isNotEmpty()) ViewerActionBar(actions)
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
private fun VideoStillOf(still: HomebaseImageData?, localThumbnail: ImageBitmap?) {
    val description = stringResource(MR.string.chat_message_video_thumbnail)
    if (localThumbnail != null) {
        Image(localThumbnail, contentDescription = description, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        return
    }
    still?.let { imageData ->
        HomebaseImage(
            imageData = imageData,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            // Under the download ring: a still that can't load leaves the backdrop, not a warning.
            error = {},
        )
    }
}

/** A video's page until it's swiped to: a player plays as soon as it's there. */
@Composable
internal fun VideoPageStill(data: FullScreenOverlay.VideoPlayerData, preload: Boolean) {
    if (preload && data.localFilePath == null) VideoPreloadEffect(remember(data) { data.toVideoData() })
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        VideoStillOf(remember(data) { data.stillImageData() }, localVideoThumbnail(data))
        VideoPlayDisc()
    }
}

/** Cropped like its tile, which the stand-in starts as. */
@Composable
private fun VideoFlightStill(still: HomebaseImageData?, localThumbnail: ImageBitmap?) {
    if (localThumbnail != null) {
        Image(localThumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        return
    }
    still?.let {
        HomebaseImage(imageData = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), error = {})
    }
}

/** A just-sent video's own thumbnail: it has no uploaded one yet. */
@Composable
private fun localVideoThumbnail(data: FullScreenOverlay.VideoPlayerData): ImageBitmap? {
    val localId = (data.uploadMessageId ?: data.messageId).takeIf { data.localFilePath != null }
    val local = localId?.let { koinInject<LocalAttachmentContextStore>().collectContext(it, data.payloadKey).value as? LocalAttachmentContext.Video }
    return remember(local?.thumbnailBytes) { local?.thumbnailBytes?.takeIf { it.isNotEmpty() }?.toImageBitmap() }
}

internal fun FullScreenOverlay.ViewMessageData.playerOf(video: PayloadDescriptor) = FullScreenOverlay.VideoPlayerData(
    fileId = fileId,
    driveId = driveId,
    payloadKey = video.key,
    // A public post's payload can have an IV, and is plaintext all the same.
    keyHeader = if (isEncrypted) video.keyHeaderIn(keyHeader) else KeyHeader.empty(),
    payload = video,
    isEncrypted = isEncrypted,
    peer = peer,
)

/** The player for [payload]; null for a photo, and for a video not uploaded yet that isn't on this device. */
internal fun FullScreenOverlay.ViewMessageData.videoPlayer(payload: PayloadDescriptor, local: LocalAttachmentContext?): FullScreenOverlay.VideoPlayerData? {
    val localFile = (local as? LocalAttachmentContext.Video)?.localFilePath
    if (!payload.isVideo() || (isEncrypted && payload.iv == null && localFile == null)) return null
    return playerOf(payload).copy(
        localFilePath = localFile,
        uploadMessageId = messageId.takeIf { localFile != null },
        messageId = messageId,
        title = title,
        userDate = userDate,
        caption = content,
    )
}

/** What opens for the selected payload: a video alone in its player, anything else in the viewer that pages them all. */
fun FullScreenOverlay.ViewMessageData.opened(local: LocalAttachmentContext? = null): FullScreenOverlay.MediaViewer =
    payloads.singleOrNull()?.let { videoPlayer(it, local) } ?: this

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
    playback: VideoPlayback,
    drawsControls: Boolean,
    onDownloadProgress: (Float) -> Unit,
    onPlayerDone: () -> Unit,
    onFailed: (VideoFailure) -> Unit,
    onRetry: () -> Unit,
    startPositionMs: Long,
    still: HomebaseImageData?,
    localThumbnail: ImageBitmap?,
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
            onError = { onDownloadProgress(1f); onFailed(it) }, onFirstFrame = onPlayerDone, onRetry = onRetry,
            startPositionMs = startPositionMs,
        )
        trimmed && drawsControls -> TrimmedClip(
            filePath = localPath,
            clipStartMs = localCtx.trimStartMs ?: 0L,
            clipEndMs = localCtx.trimEndMs ?: clipDuration,
            playback = playback,
            onFirstFrame = onPlayerDone,
            onError = onFailed,
            modifier = modifier,
        )
        trimmed -> PosterTrimmedClip(data, localCtx, localPath, still, localThumbnail, onPlayerDone, onFailed, modifier)
        else -> LocalVideoPlayerSurface(
            filePath = localPath, modifier = modifier, onFirstFrameRendered = onPlayerDone, playback = playback,
            onError = onFailed,
        )
    }
}

/** A sender-trimmed local clip, reported through [playback] relative to its own start. */
@Composable
private fun TrimmedClip(
    filePath: String,
    clipStartMs: Long,
    clipEndMs: Long,
    playback: VideoPlayback,
    onFirstFrame: () -> Unit,
    onError: (VideoFailure) -> Unit,
    modifier: Modifier,
) {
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
        onFirstFrameRendered = onFirstFrame,
        onError = onError,
    )
}

/** Web's trimmed clip: the `<video>` has no controls there, so a tap pauses it and shows the poster with a play button. */
@Composable
private fun PosterTrimmedClip(
    data: FullScreenOverlay.VideoPlayerData,
    localCtx: LocalAttachmentContext.Video,
    localPath: String,
    still: HomebaseImageData?,
    localThumbnail: ImageBitmap?,
    onFirstFrame: () -> Unit,
    onError: (VideoFailure) -> Unit,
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
            onFirstFrameRendered = onFirstFrame,
            hideWhenPaused = true,
            onError = onError,
        )
        if (!isPlaying) {
            Box(Modifier.fillMaxSize().testTag("fullScreenVideoPoster")) {
                VideoStillOf(still, localThumbnail)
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
    onNavigateToMessage: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }
    fun closingMenu(action: (() -> Unit)?): (() -> Unit)? = action?.let { act -> { showMenu = false; act() } }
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
                Text(
                    text = uploadStatus.statusLabel(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            if (onSave != null || onNavigateToMessage != null || onDelete != null || menuItems.any { it.enabled }) {
                // Gone while open, it would come back open.
                DisposableEffect(Unit) { onDispose { showMenu = false } }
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
                        onSave = closingMenu(onSave),
                        onNavigateToMessage = closingMenu(onNavigateToMessage),
                        onDelete = closingMenu(onDelete),
                    )
                }
            }
        },
        colors = viewerTopBarColors(),
    )
}
