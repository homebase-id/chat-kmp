package id.homebase.chat.widget.video

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import id.homebase.api.client.drives.files.HLS_PLAYLIST_CONTENT_TYPE
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.video.hls.HlsSegments
import id.homebase.api.video.hls.readHls
import id.homebase.api.video.VideoContent
import id.homebase.api.video.VideoPlayerData
import id.homebase.api.video.VideoPreloader
import id.homebase.api.video.resolveVideoContent
import id.homebase.api.video.videoAccess
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.resources.MR
import id.homebase.resources.cd_pause_video
import id.homebase.resources.cd_play_video
import id.homebase.resources.cd_video_frame
import id.homebase.resources.vlc_required
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.skia.Bitmap
import org.koin.compose.koinInject
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.measureTimedValue

private sealed interface VpsState {
    data object Loading : VpsState
    data class Playing(val videoPath: String, val aspectRatio: Float? = null) : VpsState
    data class Error(val failure: VideoFailure) : VpsState
}

@Composable
actual fun VideoPlayerSurface(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onProgress: (Float) -> Unit,
    muted: Boolean,
    @Suppress("UNUSED_PARAMETER") useNativeControls: Boolean,
    @Suppress("UNUSED_PARAMETER") useInlineOptimizations: Boolean,
    @Suppress("UNUSED_PARAMETER") startPositionMs: Long,
    @Suppress("UNUSED_PARAMETER") onPositionUpdate: (Long) -> Unit,
    onFirstFrame: () -> Unit,
    @Suppress("UNUSED_PARAMETER") useZoomFill: Boolean,
    onEnded: () -> Unit,
    replayToken: Int,
    // Press-and-hold pause is driven from the compact-timeline inline tile,
    // which the desktop never shows (it uses the wide split layout), so the
    // flag is accepted to satisfy the expect signature but not wired here.
    @Suppress("UNUSED_PARAMETER") paused: Boolean,
    onError: (VideoFailure) -> Unit,
    onRetry: (() -> Unit)?,
    playback: VideoPlayback?,
) {
    // ponytail: no keep-screen-awake on Desktop. There is no portable JDK API to
    // inhibit display sleep — it needs per-OS native calls (Windows
    // SetThreadExecutionState / macOS IOPMAssertion / Linux org.freedesktop.ScreenSaver)
    // and the only JDK-only alternative (a Robot mouse-jiggle) requires a
    // background timer thread that would outlive this surface. Skipped rather
    // than leaked; desktop sleep-during-playback is a minor annoyance at worst.
    val fileOperationsProvider = koinInject<id.homebase.api.file.FileOperationsProvider>()
    val payloadReader = koinInject<PayloadReader>()
    val videoPreloader = koinInject<VideoPreloader>()
    val scope = rememberCoroutineScope()
    var state by remember(data) { mutableStateOf<VpsState>(VpsState.Loading) }
    // Streamed-to-file MP4 temp (hbvid_res_*, #845) — deleted on dispose; the
    // startup sweep is the backstop.
    var tempFile by remember(data) { mutableStateOf<File?>(null) }
    var httpServer by remember(data) { mutableStateOf<HttpServer?>(null) }

    // Resolved in composable scope — stringResource can't run inside the
    // LaunchedEffect's catch block below (#959).
    val failures = rememberVideoFailures()
    val vlcRequired = rememberVlcRequired()

    DisposableEffect(data) {
        onDispose {
            httpServer?.stop(0)
            tempFile?.delete()
        }
    }

    LaunchedEffect(data) {
        onProgress(0f)
        // Nothing to play it with: say so before downloading and decrypting the whole video.
        if (withContext(Dispatchers.IO) { !nativeBackendAvailable() && !vlcAvailable() }) {
            state = VpsState.Error(vlcRequired)
            onError(vlcRequired)
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            try {
                val videoData = data.toVideoData()
                val videoAccess =
                    payloadReader.videoAccess(videoData.location)
                when (val content = resolveVideoContent(videoData, videoAccess, fileOps = fileOperationsProvider, onDownloadProgress = { onProgress(it * 0.5f) })) {
                    is VideoContent.Hls -> {
                        // Subscribe to the preloader's live bytes progress BEFORE kicking off the
                        // preload, so StateFlow's initial value and every subsequent emit lands.
                        val progressJob = scope.launch {
                            var highWater = 0f
                            videoPreloader.progressFlow(data.fileId, data.payloadKey).collect { p ->
                                // Logger.d(tag = "VideoIO") { "hls surface progress: fileId=${data.fileId} p=$p" } // floods log — fires per ~4KB HTTP chunk
                                if (p > highWater) highWater = p
                                if (highWater < 1f) onProgress(highWater)
                            }
                        }
                        // Await the preload so the first segment is cached before the player starts.
                        // If MediaItem's preload was cancelled when the chat list left composition,
                        // this is the only path that drives real progress — the player's own segment
                        // fetches bypass onDownloadProgress entirely.
                        videoPreloader.preload(videoData)
                        val segments = HlsSegments(content.originalPlaylist)
                        val server = startLocalHlsServer(segments) { segment ->
                            Logger.d(tag = "VideoHLS") { "hls segment request: fileId=${data.fileId} key=${data.payloadKey} offset=${segment.offset} length=${segment.length}" }
                            try {
                                runBlocking { videoAccess.readHls(segments, data.driveId, data.fileId, data.payloadKey, data.keyHeader, segment.offset, null) }
                            } catch (e: CancellationException) {
                                Logger.w(tag = "VideoHLS") { "segment read cancelled: fileId=${data.fileId} offset=${segment.offset}" }
                                null
                            }
                        }
                        httpServer = server
                        progressJob.cancel()
                        val m = content.metadata
                        state = VpsState.Playing(
                            server.playlistUrl(HLS_PLAYLIST_NAME),
                            if (m.widthPx > 0 && m.heightPx > 0) m.widthPx.toFloat() / m.heightPx else null,
                        )
                    }
                    is VideoContent.Mp4Bytes -> error("Mp4Bytes is the web-only variant — resolveVideoContent was given fileOps")
                    is VideoContent.Mp4File -> {
                        // Already streamed to a disposable hbvid_res_* temp by the
                        // resolver (#845) — no whole-payload RAM buffer, no second
                        // temp-file write. Deleted on dispose (see tempFile).
                        onProgress(0.8f)
                        tempFile = File(content.filePath)
                        state = VpsState.Playing(content.filePath)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(tag = "VideoIO", throwable = e) {
                    "playback setup error: fileId=${data.fileId} key=${data.payloadKey} message=${e.message}"
                }
                val failure = failures.of(e)
                state = VpsState.Error(failure)
                onError(failure)
            }
        }
    }

    Box(modifier) {
        when (val s = state) {
            // A viewer with its own controls rings its play button instead.
            VpsState.Loading -> if (playback == null) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            is VpsState.Error -> VideoErrorMessage(s.failure, Modifier.align(Alignment.Center), onRetry)
            is VpsState.Playing -> DesktopVideoPlayer(
                playback = playback,
                videoPath = s.videoPath,
                aspectRatio = s.aspectRatio,
                modifier = Modifier.fillMaxSize(),
                onFirstFrameRendered = {
                    onProgress(1f)
                    onFirstFrame()
                },
                muted = muted,
                onEnded = onEnded,
                replayToken = replayToken,
                onVlcMissing = {
                    state = VpsState.Error(vlcRequired)
                    onError(vlcRequired)
                },
            )
        }
    }
}

internal const val HLS_PLAYLIST_NAME = "index.m3u8"

private val SEGMENT_NAME = Regex("""seg(\d+)\.ts""")

private fun segmentName(index: Int) = "seg$index.ts"

// AVPlayer refuses a segment shorter than the byte range its playlist promised, so each is served whole at its own URI.
internal fun startLocalHlsServer(
    segments: HlsSegments,
    readSegment: (HlsSegments.Segment) -> ByteArray?,
): HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    val playlist = segments.decryptedPiecesPlaylist(::segmentName).encodeToByteArray()
    createContext("/") { exchange ->
        val name = exchange.requestURI.path.trimStart('/')
        if (name == HLS_PLAYLIST_NAME) {
            exchange.responseHeaders.add("Content-Type", HLS_PLAYLIST_CONTENT_TYPE)
            exchange.sendResponseHeaders(200, playlist.size.toLong())
            exchange.responseBody.use { it.write(playlist) }
            return@createContext
        }
        val segment = SEGMENT_NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.let(segments.all::getOrNull)
        if (segment == null) {
            exchange.sendResponseHeaders(404, -1)
            exchange.responseBody.close()
            return@createContext
        }
        val bytes = NativeLoadActivity.track { readSegment(segment) }
        if (bytes == null) {
            exchange.sendResponseHeaders(500, -1)
            exchange.responseBody.close()
            return@createContext
        }
        exchange.responseHeaders.add("Content-Type", "video/mp2t")
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        val range = exchange.requestHeaders.getFirst("Range")?.let { parseByteRange(it, bytes.size.toLong()) }
        when {
            range == null -> {
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            range.isEmpty() -> {
                exchange.responseHeaders.add("Content-Range", "bytes */${bytes.size}")
                exchange.sendResponseHeaders(416, -1)
                exchange.responseBody.close()
            }
            else -> {
                val count = (range.last - range.first + 1).toInt()
                exchange.responseHeaders.add("Content-Range", "bytes ${range.first}-${range.last}/${bytes.size}")
                exchange.sendResponseHeaders(206, count.toLong())
                exchange.responseBody.use { it.write(bytes, range.first.toInt(), count) }
            }
        }
    }
    executor = Executors.newFixedThreadPool(4)
    start()
}

// `bytes=a-b` or `bytes=a-` of a [size]-byte body: empty when it starts past the end, null when it isn't one of those.
private fun parseByteRange(header: String, size: Long): LongRange? {
    val spec = header.trim().removePrefix("bytes=").substringBefore(',')
    val start = spec.substringBefore('-').trim().toLongOrNull() ?: return null
    val last = spec.substringAfter('-', "").trim()
    val end = if (last.isEmpty()) size - 1 else last.toLongOrNull()?.coerceAtMost(size - 1) ?: return null
    return when {
        start >= size -> LongRange.EMPTY
        end < start -> null
        else -> start..end
    }
}

internal fun HttpServer.playlistUrl(name: String): String {
    val host = address.address
    val authority = if (host is Inet6Address) "[${host.hostAddress}]" else host.hostAddress
    return "http://$authority:${address.port}/$name"
}

// Discovery dlopens libvlccore; a broken or ABI-mismatched JNA raises UnsatisfiedLinkError,
// an Error that would otherwise escape composition and kill the Compose render loop.
private val vlcNativesProbe: Boolean by lazy {
    runCatching { NativeDiscovery().discover() }
        .onFailure { Logger.e(tag = "VideoIO", throwable = it) { "libvlc discovery failed" } }
        .getOrDefault(false)
}

internal var vlcAvailable: () -> Boolean = { vlcNativesProbe }

@Composable
internal fun VlcjPlayer(
    videoPath: String,
    modifier: Modifier,
    onFirstFrameRendered: () -> Unit = {},
    showControls: Boolean = true,
    clipStartMs: Long? = null,
    clipEndMs: Long? = null,
    externalIsPlaying: Boolean? = null,
    seekRequestMs: Long? = null,
    onPositionMs: ((Long) -> Unit)? = null,
    muted: Boolean = false,
    onEnded: () -> Unit = {},
    replayToken: Int = 0,
    playback: VideoPlayback? = null,
    onVlcMissing: (() -> Unit)? = null,
    onFailed: () -> Unit = {},
) {
    val vlcFound by produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { vlcAvailable() }
    }

    if (vlcFound != true) {
        Box(modifier, contentAlignment = Alignment.Center) {
            if (vlcFound == null) {
                if (playback == null) CircularProgressIndicator()
            } else if (onVlcMissing != null) {
                LaunchedEffect(Unit) { onVlcMissing() }
            } else {
                Text(stringResource(MR.string.vlc_required))
            }
        }
        return
    }

    val factory = remember { MediaPlayerFactory() }
    val mediaPlayer = remember { factory.mediaPlayers().newEmbeddedMediaPlayer() }

    // VLC delivers frames on its own thread. We park the latest frame in an AtomicReference
    // and pull it into Compose state via withFrameNanos, decoupling VLC's frame rate from
    // the recomposition rate. Bitmap and pixel buffer are reused across frames to avoid GC.
    // Re-keyed to videoPath so stale frames don't outlive the Bitmap that backs them
    // when the user scrolls to a different video.
    val pendingFrame = remember(videoPath) { AtomicReference<ImageBitmap?>(null) }
    var currentFrame by remember(videoPath) { mutableStateOf<ImageBitmap?>(null) }
    var isPlaying by remember(videoPath) { mutableStateOf(true) }
    // VLC's status lags play()/setPause(), so the viewer is told the driver's intent.
    var playbackWanted by remember(videoPath) { mutableStateOf(true) }
    var position by remember(videoPath) { mutableFloatStateOf(0f) }
    var duration by remember(videoPath) { mutableFloatStateOf(0f) }
    var isSeeking by remember { mutableStateOf(false) }
    var firstFrameFired by remember(videoPath) { mutableStateOf(false) }

    // Updated on VLC's internal event thread; read on the Compose thread.
    val atomicPositionMs = remember { AtomicLong(0L) }
    val atomicDurationMs = remember { AtomicLong(0L) }
    val atomicFinished = remember { AtomicBoolean(false) }
    val atomicFailed = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos {
                if (atomicFailed.getAndSet(false)) onFailed()
                pendingFrame.getAndSet(null)?.let {
                    currentFrame = it
                    if (!firstFrameFired) {
                        firstFrameFired = true
                        onFirstFrameRendered()
                    }
                }
            }
        }
    }

    LaunchedEffect(videoPath) {
        while (true) {
            if (!isSeeking) {
                val d = atomicDurationMs.get().toFloat()
                val p = atomicPositionMs.get().toFloat()
                if (d > 0f) {
                    duration = d
                    position = p
                }
            }
            if (atomicFinished.getAndSet(false)) {
                // Loop within clip when present, else snap to 0 + pause.
                if (clipStartMs != null) {
                    mediaPlayer.controls().setTime(clipStartMs)
                    position = clipStartMs.toFloat()
                    isPlaying = mediaPlayer.status().isPlaying
                } else {
                    mediaPlayer.controls().setTime(0)
                    position = 0f
                    isPlaying = false
                    playbackWanted = false
                    // End-of-clip: let the host raise its "Watch again"
                    // affordance instead of looping.
                    onEnded()
                }
            } else {
                isPlaying = mediaPlayer.status().isPlaying
            }
            onPositionMs?.invoke(atomicPositionMs.get())
            playback?.publish(position.toLong(), duration.toLong(), playbackWanted, isBuffering = false)
            delay(33)
        }
    }

    // External play/pause control (only when caller passes externalIsPlaying)
    if (externalIsPlaying != null) {
        LaunchedEffect(externalIsPlaying) {
            if (externalIsPlaying) mediaPlayer.controls().play()
            else mediaPlayer.controls().setPause(true)
        }
    }

    // Latest mute state for the VLC event thread's playing() callback to read,
    // since the listener is created once per videoPath and would otherwise close
    // over a stale value.
    val mutedState = rememberUpdatedState(muted)

    LaunchedEffect(muted) {
        mediaPlayer.audio().isMute = muted
    }

    // Replay-in-place when the host's "Watch again" bumps replayToken. Guard on
    // > 0 so the initial composition doesn't restart before first play.
    LaunchedEffect(replayToken) {
        if (replayToken > 0) {
            mediaPlayer.controls().setTime(0)
            mediaPlayer.controls().play()
            isPlaying = true
            playbackWanted = true
        }
    }

    if (playback != null) {
        playback.FollowSpeed(mediaPlayer) { mediaPlayer.controls().setRate(it) }
        DisposableEffect(playback, mediaPlayer) {
            val driver = object : VideoPlaybackDriver {
                override fun play() {
                    mediaPlayer.controls().play()
                    isPlaying = true
                    playbackWanted = true
                }

                override fun pause() {
                    mediaPlayer.controls().setPause(true)
                    isPlaying = false
                    playbackWanted = false
                }

                override fun seekTo(positionMs: Long) {
                    position = positionMs.toFloat()
                    mediaPlayer.controls().setTime(positionMs)
                }
            }
            playback.attach(driver)
            onDispose { playback.detach(driver) }
        }
    }

    // External seek requests
    if (seekRequestMs != null) {
        LaunchedEffect(seekRequestMs) {
            mediaPlayer.controls().setTime(seekRequestMs)
        }
    }

    DisposableEffect(videoPath) {
        // Reused across frames; reallocated only on resolution change.
        var skiaBitmap = Bitmap()
        var pixelBuffer = ByteArray(0)

        val surface = factory.videoSurfaces().newVideoSurface(
            object : BufferFormatCallback {
                override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat =
                    RV32BufferFormat(sourceWidth, sourceHeight)
                override fun allocatedBuffers(buffers: Array<ByteBuffer>) {}
            },
            object : RenderCallback {
                override fun display(
                    mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer,
                    nativeBuffers: Array<ByteBuffer>,
                    bufferFormat: BufferFormat,
                ) {
                    val width = bufferFormat.width
                    val height = bufferFormat.height
                    val size = width * height * 4
                    if (pixelBuffer.size != size) {
                        pixelBuffer = ByteArray(size)
                        // Close the outgoing Bitmap before dropping our only strong reference.
                        // Any ImageBitmap that wrapped it (still held in currentFrame for a frame
                        // or two) will error cleanly on the next draw instead of racing GC.
                        skiaBitmap.close()
                        skiaBitmap = Bitmap().apply { allocN32Pixels(width, height) }
                    }
                    nativeBuffers[0].rewind()
                    nativeBuffers[0].get(pixelBuffer)
                    skiaBitmap.installPixels(pixelBuffer)
                    pendingFrame.set(skiaBitmap.asComposeImageBitmap())
                }
            },
            true,
        )
        val eventListener = object : MediaPlayerEventAdapter() {
            override fun playing(mp: uk.co.caprica.vlcj.player.base.MediaPlayer) {
                // VLC creates its native audio output lazily — isMute set before the
                // media is actually playing is silently ignored, which is why an
                // autoplaying (muted) moment still emitted sound. Re-apply mute here,
                // once the audio output exists. Read the current Compose state so a
                // toggle that landed during the async start is honoured too.
                mp.audio().isMute = mutedState.value
            }
            override fun timeChanged(mp: uk.co.caprica.vlcj.player.base.MediaPlayer, newTime: Long) {
                atomicPositionMs.set(newTime)
            }
            override fun lengthChanged(mp: uk.co.caprica.vlcj.player.base.MediaPlayer, newLength: Long) {
                atomicDurationMs.set(newLength)
            }
            override fun finished(mp: uk.co.caprica.vlcj.player.base.MediaPlayer) {
                atomicFinished.set(true)
            }
            override fun error(mp: uk.co.caprica.vlcj.player.base.MediaPlayer) {
                atomicFailed.set(true)
            }
        }

        mediaPlayer.videoSurface().set(surface)
        mediaPlayer.events().addMediaPlayerEventListener(eventListener)

        // VLC media options: :start-time and :stop-time accept seconds as floats.
        val mediaOpts = buildList {
            if (clipStartMs != null && clipStartMs > 0) {
                add(":start-time=${clipStartMs / 1000.0}")
            }
            if (clipEndMs != null && clipEndMs > 0) {
                add(":stop-time=${clipEndMs / 1000.0}")
            }
        }.toTypedArray()
        if (mediaOpts.isNotEmpty()) {
            mediaPlayer.media().play(videoPath, *mediaOpts)
        } else {
            mediaPlayer.media().play(videoPath)
        }
        // Mute is applied in the playing() event above — VLC ignores isMute set
        // before its native audio output exists, so setting it here would be a no-op.

        onDispose {
            mediaPlayer.events().removeMediaPlayerEventListener(eventListener)
            mediaPlayer.controls().stop()
            mediaPlayer.release()
            factory.release()
            // release() above joins VLC's render threads, so no more display() calls can land.
            // Safe to close the Bitmap now; also drop any pending frame that still wraps it.
            pendingFrame.set(null)
            skiaBitmap.close()
        }
    }

    Box(modifier, contentAlignment = Alignment.Center) {
        val frame = currentFrame
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = stringResource(MR.string.cd_video_frame),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else if (playback == null) {
            CircularProgressIndicator()
        }

        if (showControls && playback == null) TransportBar(
            isPlaying = isPlaying,
            position = position,
            duration = duration,
            onTogglePlay = {
                if (isPlaying) {
                    mediaPlayer.controls().setPause(true)
                } else {
                    mediaPlayer.controls().play()
                }
                isPlaying = !isPlaying
            },
            onSeek = { fraction ->
                isSeeking = true
                position = fraction * duration
                mediaPlayer.controls().setTime(position.toLong())
            },
            onSeekFinished = { isSeeking = false },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun TransportBar(
    isPlaying: Boolean,
    position: Float,
    duration: Float,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.5f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(onClick = onTogglePlay) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = stringResource(if (isPlaying) MR.string.cd_pause_video else MR.string.cd_play_video),
                tint = Color.White,
            )
        }
        Text(
            text = formatMs(position.toLong()),
            color = Color.White,
            fontSize = 12.sp,
        )
        SeekBar(
            fraction = if (duration > 0f) position / duration else 0f,
            onSeek = onSeek,
            onSeekFinished = onSeekFinished,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatMs(duration.toLong()),
            color = Color.White,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun SeekBar(
    fraction: Float,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackColor = Color.White.copy(alpha = 0.4f)
    val fillColor = Color.White
    val thumbRadius = 6.dp

    Box(
        modifier = modifier
            .height(36.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val width = size.width.toFloat()
                    onSeek((down.position.x / width).coerceIn(0f, 1f))
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        change.consume()
                        onSeek((change.position.x / width).coerceIn(0f, 1f))
                    } while (event.changes.any { it.pressed })
                    onSeekFinished()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(4.dp)) {
            val trackY = size.height / 2f
            // Track background
            drawLine(
                color = trackColor,
                start = Offset(0f, trackY),
                end = Offset(size.width, trackY),
                strokeWidth = size.height,
            )
            // Filled portion
            drawLine(
                color = fillColor,
                start = Offset(0f, trackY),
                end = Offset(size.width * fraction, trackY),
                strokeWidth = size.height,
            )
            // Thumb
            drawCircle(
                color = fillColor,
                radius = thumbRadius.toPx(),
                center = Offset(size.width * fraction, trackY),
            )
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

actual val platformVideoControlsStyle: VideoControlsStyle? = VideoControlsStyle.Android

actual val playsMotionClips: Boolean = false

@Composable
internal fun rememberVlcRequired(): VideoFailure {
    val message = stringResource(MR.string.vlc_required)
    return remember(message) { VideoFailure(message) }
}
