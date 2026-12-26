@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.canPlayFastForward
import platform.AVFoundation.canPlayFastReverse
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.defaultRate
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.seekToTime
import platform.AVFoundation.setRate
import platform.AVFoundation.timeControlStatus
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake

private fun Double.toMs(): Long = if (isFinite()) (this * 1000.0).toLong().coerceAtLeast(0L) else 0L

private fun AVPlayer.positionMs(): Long = CMTimeGetSeconds(currentTime()).toMs()

private fun AVPlayer.durationMs(): Long = currentItem?.let { CMTimeGetSeconds(it.duration).toMs() } ?: 0L

private fun AVPlayer.atEnd(): Boolean = durationMs().let { it > 0 && positionMs() >= it - 50 }

/** Drives and reports [player] through [playback] while both exist; see [VideoPlayback] for the contract. */
@Composable
internal fun BindAvPlayback(player: AVPlayer?, playback: VideoPlayback?) {
    if (player == null || playback == null) return
    DisposableEffect(player, playback) {
        val driver = object : VideoPlaybackDriver {
            override fun play() {
                if (player.atEnd()) player.seekToTime(CMTimeMake(0, 1))
                player.play()
            }

            override fun pause() = player.pause()

            override fun seekTo(positionMs: Long) {
                player.seekToTime(CMTimeMake(positionMs, 1000), toleranceBefore = CMTimeMake(0, 1), toleranceAfter = CMTimeMake(0, 1))
            }

            override fun setRate(rate: Float): Boolean {
                val item = player.currentItem
                when {
                    rate == 0f -> player.pause()
                    // At the speed the person chose.
                    rate == 1f -> player.play()
                    rate < 0f && item?.canPlayFastReverse != true -> return false
                    // Our HLS has no I-frame playlist, so canPlayFastForward is false, yet AVPlayer plays it at 2×.
                    rate > 2f && item?.canPlayFastForward != true -> return false
                    else -> player.setRate(rate)
                }
                return true
            }
        }
        playback.attach(driver)
        onDispose { playback.detach(driver) }
    }
    playback.FollowSpeed(player) { speed ->
        // What play() uses from now on; setting the rate itself would start a paused video.
        player.defaultRate = speed
        if (player.rate != 0f) player.setRate(speed)
    }
    LaunchedEffect(player, playback) {
        while (true) {
            val waiting = player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
            playback.publish(
                positionMs = player.positionMs(),
                durationMs = player.durationMs(),
                isPlaying = player.rate != 0f || waiting,
                isBuffering = waiting,
            )
            delay(100)
        }
    }
}
