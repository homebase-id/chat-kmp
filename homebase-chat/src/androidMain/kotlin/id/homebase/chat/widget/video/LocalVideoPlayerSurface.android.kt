package id.homebase.chat.widget.video

import android.os.Handler
import android.view.Gravity
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.os.Looper
import androidx.compose.runtime.Composable
import co.touchlab.kermit.Logger
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import id.homebase.core.util.KeepScreenOn

@Composable
actual fun LocalVideoPlayerSurface(
    filePath: String,
    modifier: Modifier,
    onFirstFrameRendered: (() -> Unit)?,
    playback: VideoPlayback?,
    onError: ((VideoFailure) -> Unit)?,
) {
    val context = LocalContext.current
    val playbackFailure = rememberPlaybackFailure()
    val currentOnError by rememberUpdatedState(onError)
    val player = remember(filePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(filePath.toUri()))
            prepare()
            playWhenReady = true
        }
    }

    val fitted = rememberFittedSurface(filePath, onFirstFrameRendered)

    // Keep the screen awake only while actually playing (#1025).
    val playing = remember(filePath) { mutableStateOf(false) }
    KeepScreenOn(playing.value)
    BindExoPlayback(player, playback)

    DisposableEffect(filePath) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = fitted.firstFrame.rendered()
            override fun onVideoSizeChanged(videoSize: VideoSize) = fitted.firstFrame.resized()
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    player.seekTo(0)
                    player.pause()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing.value = isPlaying
            }
            override fun onPlayerError(error: PlaybackException) {
                Logger.e(tag = "VideoIO", throwable = error) { "local player error: code=${error.errorCodeName} file=$filePath" }
                currentOnError?.invoke(playbackFailure(error))
            }
        }
        player.addListener(listener)
        onDispose {
            fitted.firstFrame.close()
            player.removeListener(listener)
            playing.value = false
            player.release()
        }
    }

    // Keyed so a new path gets a view bound to its own player and gate.
    key(filePath) {
        AndroidView(
            // Not a SurfaceView: the compositor moves it frames after the layout, so a cover lifted on time still shows
            // the stretched frame.
            factory = { ctx ->
                fitted.inflate(ctx).apply {
                    this.player = player
                    useController = playback == null
                    isClickable = playback == null
                    isFocusable = playback == null
                }
            },
            onRelease = { fitted.release() },
            modifier = modifier,
        )
    }
}

@Composable
actual fun TrimmableVideoPlayerSurface(
    filePath: String,
    clipStartMs: Long,
    clipEndMs: Long,
    isPlaying: Boolean,
    seekRequestMs: Long?,
    onPositionMs: (Long) -> Unit,
    modifier: Modifier,
    onFirstFrameRendered: (() -> Unit)?,
    hideWhenPaused: Boolean,
    onError: ((VideoFailure) -> Unit)?,
) {
    val context = LocalContext.current
    val onPositionMsState = rememberUpdatedState(onPositionMs)
    val playbackFailure = rememberPlaybackFailure()
    val currentOnError by rememberUpdatedState(onError)

    val player = remember(filePath) {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = isPlaying
            // controls are drawn by the trim screen; PlayerView below has them off.
        }
    }

    // Keep the screen awake only while this clip is actively playing (#1025),
    // driven off the external play flag.
    KeepScreenOn(isPlaying)

    // Rebuild MediaItem clip whenever the trim range changes; ExoPlayer applies it
    // on prepare without re-buffering the underlying source.
    DisposableEffect(filePath, clipStartMs, clipEndMs) {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clipStartMs)
            .setEndPositionMs(clipEndMs)
            .build()
        val item = MediaItem.Builder()
            .setUri(filePath.toUri())
            .setClippingConfiguration(clipping)
            .build()
        player.setMediaItem(item)
        player.prepare()

        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                onFirstFrameRendered?.invoke()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    // Loop within clip range
                    player.seekTo(0)
                    player.playWhenReady = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Logger.e(tag = "VideoIO", throwable = error) { "local player error: code=${error.errorCodeName} file=$filePath" }
                currentOnError?.invoke(playbackFailure(error))
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    DisposableEffect(filePath) {
        onDispose { player.release() }
    }

    // Apply external play/pause
    LaunchedEffect(isPlaying) {
        player.playWhenReady = isPlaying
    }

    // External seek requests — ExoPlayer treats clip as 0-based, so we subtract clipStart.
    LaunchedEffect(seekRequestMs) {
        seekRequestMs?.let { ms ->
            val rel = (ms - clipStartMs).coerceAtLeast(0L)
            player.seekTo(rel)
        }
    }

    // ~30 Hz position pump via the main looper.
    DisposableEffect(filePath) {
        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            override fun run() {
                val absPos = player.currentPosition + clipStartMs
                onPositionMsState.value(absPos)
                handler.postDelayed(this, 33)
            }
        }
        handler.post(runnable)
        onDispose { handler.removeCallbacks(runnable) }
    }

    // A bare surface: PlayerView inflates its whole controller even with useController off, ~300 ms on main.
    AndroidView(
        factory = { ctx ->
            AspectRatioFrameLayout(ctx).apply {
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                val surface = SurfaceView(ctx)
                addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
                player.setVideoSurfaceView(surface)
                fun fit(size: VideoSize) {
                    if (size.width > 0 && size.height > 0) setAspectRatio(size.width * size.pixelWidthHeightRatio / size.height)
                }
                fit(player.videoSize)
                player.addListener(object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) = fit(videoSize)
                })
            }
        },
        modifier = modifier,
    )
}
