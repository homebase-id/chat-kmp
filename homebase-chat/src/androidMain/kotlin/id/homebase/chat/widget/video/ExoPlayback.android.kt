package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/** Drives and reports [player] through [playback] while both exist; see [VideoPlayback] for the contract. */
@Composable
internal fun BindExoPlayback(player: Player?, playback: VideoPlayback?) {
    if (player == null || playback == null) return
    DisposableEffect(player, playback) {
        val driver = object : VideoPlaybackDriver {
            override fun play() {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            }

            override fun pause() = player.pause()

            override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

            // ExoPlayer can't play backwards; the Android style never asks it to.
            override fun setRate(rate: Float) {
                if (rate <= 0f) player.pause() else player.setPlaybackSpeed(rate).also { player.play() }
            }
        }
        playback.attach(driver)
        onDispose { playback.detach(driver) }
    }
    LaunchedEffect(player, playback) {
        while (true) {
            val state = player.playbackState
            val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            playback.publish(
                positionMs = player.currentPosition,
                durationMs = duration,
                isPlaying = player.playWhenReady && state != Player.STATE_ENDED,
                isBuffering = player.playWhenReady && state == Player.STATE_BUFFERING,
            )
            delay(100)
        }
    }
}
