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

            override fun seekTo(positionMs: Long) {
                // ENDED keeps playWhenReady, so a seek out of it would resume on its own.
                if (player.playbackState == Player.STATE_ENDED) player.playWhenReady = false
                player.seekTo(positionMs)
            }
        }
        playback.attach(driver)
        onDispose { playback.detach(driver) }
    }
    playback.FollowSpeed(player) { player.setPlaybackSpeed(it) }
    LaunchedEffect(player, playback) {
        while (true) {
            val state = player.playbackState
            val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            playback.publish(
                positionMs = player.currentPosition,
                durationMs = duration,
                // IDLE is where a playback error leaves the player, with playWhenReady still set.
                isPlaying = player.playWhenReady && state != Player.STATE_ENDED && state != Player.STATE_IDLE,
                isBuffering = player.playWhenReady && state == Player.STATE_BUFFERING,
            )
            delay(100)
        }
    }
}
