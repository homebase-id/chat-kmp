package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import co.touchlab.kermit.Logger
import io.github.kdroidfilter.composemediaplayer.DefaultVideoPlayerState
import io.github.kdroidfilter.composemediaplayer.InitialPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerSurface as ComposeMediaPlayerSurface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val NATIVE_FIRST_FRAME_WATCHDOG_MS = 8_000L
private const val PACE_WINDOW_MS = 300L

// AVPlayer failures never reach Kotlin in 0.10.0, so "no frame" is judged by silence: a localhost segment fetch
// still in flight, or finished within the window, means the load is progressing and the deadline slides.
internal object NativeLoadActivity {
    private val inFlight = AtomicInteger(0)
    private val lastEndMs = AtomicLong(0)

    fun <T> track(block: () -> T): T {
        inFlight.incrementAndGet()
        try {
            return block()
        } finally {
            lastEndMs.set(System.currentTimeMillis())
            inFlight.decrementAndGet()
        }
    }

    fun busy(): Boolean = inFlight.get() > 0

    fun lastActivityMs(): Long = lastEndMs.get()
}

private val isMac = System.getProperty("os.name").lowercase().contains("mac")

// The dylib's minos is 14.0; Windows uses Media Foundation. Linux needs GStreamer, which the probe finds out.
private fun osHasNativeBackend(): Boolean {
    if (!isMac) return true
    return (System.getProperty("os.version").substringBefore('.').toIntOrNull() ?: 0) >= 14
}

// The state constructor only starts an async init, so the library load is forced here; load() returns false instead of throwing.
// NativeLibraryLoader is internal to the library, hence reflection.
internal var nativeLibraryLoad: () -> Boolean = {
    val loader = Class.forName("io.github.kdroidfilter.composemediaplayer.util.NativeLibraryLoader")
    loader.getMethod("load", String::class.java, Class::class.java)
        .invoke(loader.getField("INSTANCE").get(null), "NativeVideoPlayer", loader) as Boolean
}

private val nativeBackendProbe: Boolean by lazy { probeNativeBackend() }

internal fun probeNativeBackend(): Boolean =
    osHasNativeBackend() &&
        runCatching { nativeLibraryLoad() }
            .onFailure { Logger.w(tag = "VideoIO", throwable = it) { "native video backend unavailable" } }
            .getOrDefault(false)

internal var nativeBackendAvailable: () -> Boolean = { nativeBackendProbe }

internal enum class DesktopVideoBackend { NATIVE, VLC }

@Composable
internal fun DesktopVideoPlayer(
    videoPath: String,
    modifier: Modifier,
    aspectRatio: Float? = null,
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
    onBackendChosen: (DesktopVideoBackend) -> Unit = {},
    playback: VideoPlayback? = null,
    onVlcMissing: (() -> Unit)? = null,
    onFailed: () -> Unit = {},
) {
    val nativeOk by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { nativeBackendAvailable() } }
    var useVlc by remember(videoPath) { mutableStateOf(false) }
    val chosen = when {
        nativeOk == null -> null
        nativeOk == false || useVlc -> DesktopVideoBackend.VLC
        else -> DesktopVideoBackend.NATIVE
    }
    val onBackend = rememberUpdatedState(onBackendChosen)
    LaunchedEffect(chosen) { chosen?.let { onBackend.value(it) } }
    when (chosen) {
        null -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        DesktopVideoBackend.VLC -> VlcjPlayer(
            videoPath, modifier, onFirstFrameRendered, showControls, clipStartMs, clipEndMs,
            externalIsPlaying, seekRequestMs, onPositionMs, muted, onEnded, replayToken, playback, onVlcMissing, onFailed,
        )
        DesktopVideoBackend.NATIVE -> NativeAvPlayer(
            videoPath, aspectRatio, modifier, onFirstFrameRendered, showControls, clipStartMs, clipEndMs,
            externalIsPlaying, seekRequestMs, onPositionMs, muted, onEnded, replayToken,
            onUnplayable = { useVlc = true },
            playback = playback,
        )
    }
}

@Composable
internal fun NativeAvPlayer(
    videoPath: String,
    aspectRatio: Float?,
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
    onUnplayable: () -> Unit,
    watchdogMs: Long = NATIVE_FIRST_FRAME_WATCHDOG_MS,
    playback: VideoPlayback? = null,
) {
    val state = remember(videoPath) { DefaultVideoPlayerState() }
    val ended = remember(videoPath) { AtomicBoolean(false) }
    var firstFrame by remember(videoPath) { mutableStateOf(false) }
    var isPlaying by remember(videoPath) { mutableStateOf(true) }
    var playbackWanted by remember(videoPath) { mutableStateOf(true) }
    var pullingFrame by remember(videoPath) { mutableStateOf(false) }
    var position by remember(videoPath) { mutableFloatStateOf(0f) }
    var duration by remember(videoPath) { mutableFloatStateOf(0f) }
    var isSeeking by remember(videoPath) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mutedState = rememberUpdatedState(muted)
    val onFirstFrame = rememberUpdatedState(onFirstFrameRendered)
    val onEndedState = rememberUpdatedState(onEnded)
    val onPosition = rememberUpdatedState(onPositionMs)
    val onUnplayableState = rememberUpdatedState(onUnplayable)

    fun applyVolume() {
        state.volume = if (mutedState.value) 0f else 1f
    }

    // Only while it plays: a Mac's player starts when it's given a speed while paused.
    fun applySpeed() {
        val speed = playback?.speed ?: return
        // It ignores the speed it was last given, so that one differs by a hair.
        val repeated = isMac && playback.isSlow && state.playbackSpeed == speed
        state.playbackSpeed = if (repeated) speed + 0.001f else speed
    }

    fun seekNow(ms: Long): Boolean {
        val d = state.duration
        if (d <= 0.0) return false
        state.seekTo((ms / 1000.0 / d * 1000.0).toFloat().coerceIn(0f, 1000f))
        return true
    }

    suspend fun seekMs(ms: Long, thenPause: Boolean) {
        if (!seekNow(ms)) return
        if (thenPause) {
            // 0.10.0 does not repaint after a paused seek; a brief muted play pulls the new frame in.
            state.volume = 0f
            pullingFrame = true
            try {
                state.play()
                delay(150)
                if (!playbackWanted) state.pause()
            } finally {
                pullingFrame = false
                applyVolume()
            }
        }
    }

    DisposableEffect(videoPath) {
        state.onPlaybackEnded = { ended.set(true) }
        applyVolume()
        state.openUri(videoPath, InitialPlayerState.PLAY)
        onDispose { state.dispose() }
    }

    LaunchedEffect(muted) { applyVolume() }

    LaunchedEffect(videoPath) {
        val openedAt = System.currentTimeMillis()
        var paceFrom: Pair<Long, Long>? = null
        while (true) {
            if (!firstFrame) {
                if (state.hasMedia && !state.isLoading && state.error == null) {
                    firstFrame = true
                    if (clipStartMs != null && clipStartMs > 0) seekMs(clipStartMs, thenPause = false)
                    onFirstFrame.value()
                } else if (state.error != null ||
                    (!NativeLoadActivity.busy() &&
                        System.currentTimeMillis() - maxOf(openedAt, NativeLoadActivity.lastActivityMs()) > watchdogMs)
                ) {
                    Logger.w(tag = "VideoIO") { "native player gave no frame (error=${state.error}): $videoPath" }
                    onUnplayableState.value()
                    return@LaunchedEffect
                }
            } else {
                val tMs = (state.currentTime * 1000).toLong()
                // A paused seek to the clip's end plays 150 ms past it to pull the frame; that isn't the clip ending.
                if (clipEndMs != null && clipEndMs > 0 && tMs >= clipEndMs && !pullingFrame) {
                    seekMs(clipStartMs ?: 0L, thenPause = false)
                } else if (ended.getAndSet(false)) {
                    if (clipStartMs != null) {
                        seekMs(clipStartMs, thenPause = false)
                        state.play()
                    } else {
                        isPlaying = false
                        playbackWanted = false
                        onEndedState.value()
                    }
                }
                if (!isSeeking) {
                    duration = (state.duration * 1000).toFloat()
                    position = tMs.toFloat()
                }
                // A Mac's player goes back to 1× after a play or a seek, whenever that lands. Only its pace tells.
                val now = System.nanoTime() / 1_000_000
                val from = paceFrom
                if (!isMac || playback?.isSlow != true || !playbackWanted) {
                    paceFrom = null
                } else if (from == null) {
                    paceFrom = now to tMs
                } else if (now - from.first >= PACE_WINDOW_MS) {
                    // Faster than this is a seek.
                    if ((tMs - from.second).toFloat() / (now - from.first) in 0.8f..1.5f) applySpeed()
                    paceFrom = now to tMs
                }
                if (!ended.get()) isPlaying = state.isPlaying
                onPosition.value?.invoke(tMs)
                // The player reads as playing during a paused seek's muted frame pull; the driver's intent doesn't.
                playback?.publish(position.toLong(), duration.toLong(), playbackWanted, isBuffering = false)
            }
            delay(33)
        }
    }

    if (externalIsPlaying != null) {
        LaunchedEffect(externalIsPlaying, firstFrame) {
            playbackWanted = externalIsPlaying
            if (!firstFrame) return@LaunchedEffect
            if (externalIsPlaying) state.play() else state.pause()
            isPlaying = externalIsPlaying
        }
    }

    if (seekRequestMs != null) {
        LaunchedEffect(seekRequestMs, firstFrame) {
            if (firstFrame) seekMs(seekRequestMs, thenPause = !playbackWanted)
        }
    }

    LaunchedEffect(replayToken) {
        if (replayToken > 0) {
            ended.set(false)
            state.restart()
            isPlaying = true
            playbackWanted = true
        }
    }

    if (playback != null && firstFrame) {
        playback.FollowSpeed(state) { if (playbackWanted) applySpeed() }
        DisposableEffect(playback) {
            val driver = object : VideoPlaybackDriver {
                // A paused seek's frame-pulling pause must not land after a play() that follows it.
                var seekJob: Job? = null
                var pendingSeekMs: Long? = null

                override fun play() {
                    if (seekJob?.isActive == true) {
                        seekJob?.cancel()
                        pendingSeekMs?.let(::seekNow)
                    }
                    // A cancelled seek leaves the volume at 0.
                    applyVolume()
                    playbackWanted = true
                    // An end the poll hasn't read yet would otherwise stop the restarted video.
                    ended.set(false)
                    if (duration > 0f && position >= duration - 250f) state.restart() else state.play()
                    isPlaying = true
                    applySpeed()
                }

                override fun pause() {
                    playbackWanted = false
                    state.pause()
                    isPlaying = false
                }

                override fun seekTo(positionMs: Long) {
                    position = positionMs.toFloat()
                    seekJob?.cancel()
                    pendingSeekMs = positionMs
                    val paused = !playbackWanted
                    seekJob = scope.launch { seekMs(positionMs, thenPause = paused) }
                }
            }
            playback.attach(driver)
            onDispose { playback.detach(driver) }
        }
    }

    Box(modifier, contentAlignment = Alignment.Center) {
        ComposeMediaPlayerSurface(
            playerState = state,
            modifier = if (aspectRatio != null) Modifier.aspectRatio(aspectRatio) else Modifier.fillMaxSize(),
            contentScale = if (aspectRatio != null) ContentScale.FillBounds else ContentScale.Fit,
        )
        if (!firstFrame) CircularProgressIndicator()
        if (showControls && playback == null && firstFrame) TransportBar(
            isPlaying = isPlaying,
            position = position,
            duration = duration,
            onTogglePlay = {
                if (isPlaying) state.pause() else state.play()
                isPlaying = !isPlaying
                playbackWanted = isPlaying
            },
            onSeek = { fraction ->
                isSeeking = true
                position = fraction * duration
                state.seekTo(fraction * 1000f)
            },
            onSeekFinished = {
                isSeeking = false
                if (!state.isPlaying) scope.launch { seekMs(position.toLong(), thenPause = true) }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
