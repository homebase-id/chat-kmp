@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import co.touchlab.kermit.Logger
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitViewController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.seekToTime
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSNotificationCenter
import id.homebase.api.file.nsFileUrl
import id.homebase.core.audio.AudioSession
import id.homebase.core.util.KeepScreenOn

@Composable
actual fun LocalVideoPlayerSurface(
    filePath: String,
    modifier: Modifier,
    onFirstFrameRendered: (() -> Unit)?,
    playback: VideoPlayback?,
    onError: ((VideoFailure) -> Unit)?,
) {
    val player = remember(filePath) {
        AudioSession.ensurePlaybackCapable()
        AVPlayer(uRL = nsFileUrl(filePath)).also { Logger.i(tag = TAG) { "Player created" } }
    }
    BindAvPlayback(player, playback)

    val controller = remember { mutableStateOf<AVPlayerViewController?>(null) }
    AwaitReadyForDisplay(controller.value, filePath, onFirstFrameRendered, onError)

    // Keep the screen awake while this local clip plays (#1025). It plays from
    // mount until it reaches the end (then seeks-to-0 + pauses), so the wake is
    // held from mount and released on end and on dispose.
    // ponytail: pausing via AVPlayerViewController's own controls doesn't notify
    // us, so a mid-clip pause keeps the timer disabled until dismissal — a minor
    // battery cost in the uncommon "pause and leave it" case. KVO on rate if it
    // ever matters.
    val ended = remember(filePath) { mutableStateOf(false) }
    KeepScreenOn(if (playback != null) playback.isPlaying else !ended.value)

    DisposableEffect(filePath) {
        val observer = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = player.currentItem,
            queue = null,
        ) {
            ended.value = true
            player.seekToTime(CMTimeMake(0, 1))
            player.pause()
        }
        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
            player.pause()
        }
    }

    UIKitViewController(
        factory = {
            AVPlayerViewController().apply {
                this.player = player
                showsPlaybackControls = playback == null
                player.play()
                Logger.i(tag = TAG) { "Playing" }
            }.also { controller.value = it }
        },
        modifier = modifier,
        properties = if (playback != null) UIKitInteropProperties(interactionMode = null) else UIKitInteropProperties(),
    )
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
    val onPositionMsState = rememberUpdatedState(onPositionMs)

    val player = remember(filePath) {
        AudioSession.ensurePlaybackCapable()
        val asset = AVURLAsset.URLAssetWithURL(nsFileUrl(filePath), null)
        val item = AVPlayerItem(asset)
        AVPlayer(playerItem = item).also { Logger.i(tag = TAG) { "Trimmable player created" } }
    }

    val controller = remember { mutableStateOf<AVPlayerViewController?>(null) }
    AwaitReadyForDisplay(controller.value, filePath, onFirstFrameRendered, onError)

    // Keep the screen awake only while this clip is actively playing (#1025),
    // driven off the external isPlaying flag.
    KeepScreenOn(isPlaying)

    // Apply external play/pause
    LaunchedEffect(isPlaying) {
        if (isPlaying) player.play() else player.pause()
    }

    // External seek requests
    LaunchedEffect(seekRequestMs) {
        seekRequestMs?.let { ms ->
            player.seekToTime(CMTimeMake(ms, 1000), toleranceBefore = CMTimeMake(0, 1), toleranceAfter = CMTimeMake(0, 1))
        }
    }

    // Loop within [clipStartMs, clipEndMs] via the periodic observer.
    DisposableEffect(filePath, clipStartMs, clipEndMs) {
        val endObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = player.currentItem,
            queue = null,
        ) {
            player.seekToTime(CMTimeMake(clipStartMs, 1000))
            if (isPlaying) player.play() else player.pause()
        }

        // ~30 Hz position observer that also enforces clip end.
        val timeObserver = player.addPeriodicTimeObserverForInterval(
            interval = CMTimeMake(33, 1000),
            queue = null,
        ) { _ ->
            val secs = CMTimeGetSeconds(player.currentTime())
            val ms = if (secs.isNaN()) 0L else (secs * 1000.0).toLong()
            if (ms >= clipEndMs) {
                player.seekToTime(CMTimeMake(clipStartMs, 1000))
                onPositionMsState.value(clipStartMs)
            } else {
                onPositionMsState.value(ms)
            }
        }

        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(endObserver)
            player.removeTimeObserver(timeObserver)
            player.pause()
        }
    }

    UIKitViewController(
        factory = {
            AVPlayerViewController().apply {
                this.player = player
                this.showsPlaybackControls = false
            }.also { controller.value = it }
        },
        modifier = modifier,
        properties = UIKitInteropProperties(interactionMode = null),
    )
}

// readyForDisplay has no callback reachable from Kotlin (KVO is an NSObject category), so poll it.
@Composable
private fun AwaitReadyForDisplay(
    controller: AVPlayerViewController?,
    filePath: String,
    onReady: (() -> Unit)?,
    onError: ((VideoFailure) -> Unit)?,
) {
    if (onReady == null && onError == null) return
    val currentOnReady by rememberUpdatedState(onReady)
    val reportUnplayable = rememberUnplayableReport(onError)
    LaunchedEffect(controller, filePath) {
        val c = controller ?: return@LaunchedEffect
        while (!c.readyForDisplay) {
            if (c.player?.currentItem?.status == AVPlayerItemStatusFailed) {
                Logger.w(tag = TAG) { "Unplayable: ${c.player?.currentItem?.error?.localizedDescription}" }
                reportUnplayable()
                return@LaunchedEffect
            }
            delay(16)
        }
        Logger.i(tag = TAG) { "Ready for display" }
        currentOnReady?.invoke()
    }
}

private const val TAG = "LocalVideo"
