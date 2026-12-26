package id.homebase.chat.widget.video

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoPlaybackTest {

    private class FakeDriver : VideoPlaybackDriver {
        val calls = mutableListOf<String>()
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun seekTo(positionMs: Long) { calls += "seek $positionMs" }
        override fun setRate(rate: Float): Boolean { calls += "rate $rate"; return true }
    }

    private fun playback(isPlaying: Boolean, durationMs: Long = 60_000, positionMs: Long = 10_000) =
        VideoPlayback().apply { publish(positionMs, durationMs, isPlaying, isBuffering = false) }

    @Test
    fun remainingTimeIsTheTimeLeftInEachSignalFormat() {
        assertEquals("–00:50", formatRemainingTime(10_000, 60_000, VideoControlsStyle.Android))
        assertEquals("-0:50", formatRemainingTime(10_000, 60_000, VideoControlsStyle.Ios))
        assertEquals("01:05", formatPlaybackTime(65_400, VideoControlsStyle.Android))
        assertEquals("1:05", formatPlaybackTime(65_400, VideoControlsStyle.Ios))
        assertEquals("75:00", formatPlaybackTime(75 * 60_000L, VideoControlsStyle.Ios))
        assertEquals("-0:00", formatRemainingTime(70_000, 60_000, VideoControlsStyle.Ios))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun slowMotionIsHalfSpeedAndOnlyOfferedWithAPlayerThatFollowsIt() = runComposeUiTest {
        val playback = VideoPlayback()
        val speeds = mutableListOf<Float>()
        var player by mutableStateOf<String?>(null)
        setContent { player?.let { playback.FollowSpeed(it) { speed -> speeds += speed } } }
        waitForIdle()
        assertEquals(false, playback.takesSpeed)

        player = "first"
        waitForIdle()
        assertEquals(true, playback.takesSpeed)
        playback.toggleSlowMotion()
        waitForIdle()
        // Tried again after a failure: the new player goes on at the chosen speed.
        player = "second"
        waitForIdle()
        assertEquals(true, playback.takesSpeed)
        playback.toggleSlowMotion()
        waitForIdle()
        assertEquals(listOf(1f, 0.5f, 0.5f, 1f), speeds)

        player = null
        waitForIdle()
        assertEquals(false, playback.takesSpeed)
    }

    @Test
    fun scrubbingPausesAndResumesOnlyWhenItWasPlaying() {
        val driver = FakeDriver()
        val playing = playback(isPlaying = true).apply { attach(driver) }
        ScrubSession(playing).run {
            start(20_000)
            move(30_000)
            stop(40_000)
        }
        assertEquals(listOf("pause", "seek 20000", "seek 30000", "seek 40000", "play"), driver.calls)

        driver.calls.clear()
        val paused = playback(isPlaying = false).apply { attach(driver) }
        ScrubSession(paused).run {
            start(20_000)
            stop(40_000)
        }
        assertEquals(listOf("pause", "seek 20000", "seek 40000"), driver.calls)
    }

    @Test
    fun aSecondScrubBeforeTheNextPublishStillResumes() {
        val driver = FakeDriver()
        val playback = playback(isPlaying = true).apply { attach(driver) }
        val session = ScrubSession(playback)
        session.start(20_000)
        session.stop(20_000)
        session.start(30_000)
        session.stop(30_000)
        assertEquals("play", driver.calls.last())
    }

    @Test
    fun aQuickSecondSkipStartsFromTheFirstSkipsTarget() {
        val driver = FakeDriver()
        val playback = playback(isPlaying = false, positionMs = 10_000).apply { attach(driver) }
        playback.skipBy(SKIP_INTERVAL_MS)
        playback.publish(10_000, 60_000, isPlaying = false, isBuffering = false)
        playback.skipBy(SKIP_INTERVAL_MS)
        assertEquals(listOf("seek 25000", "seek 40000"), driver.calls)
        repeat(20) { playback.publish(10_000, 60_000, isPlaying = false, isBuffering = false) }
        assertEquals(10_000, playback.positionMs, "a player that lands elsewhere wins after a few polls")
    }

    @Test
    fun aSeekWithNoPlayerAttachedIsDropped() {
        val playback = playback(isPlaying = false)
        playback.seekTo(30_000)
        assertEquals(10_000, playback.positionMs)
    }

    @Test
    fun aStalePublishDoesNotMoveTheThumbWhileScrubbing() {
        val playback = playback(isPlaying = true).apply { attach(FakeDriver()) }
        val session = ScrubSession(playback)
        session.start(40_000)
        playback.publish(10_000, 60_000, isPlaying = false, isBuffering = false)
        assertEquals(40_000, playback.positionMs)
        session.stop(45_000)
        playback.publish(46_000, 60_000, isPlaying = true, isBuffering = false)
        assertEquals(46_000, playback.positionMs)
    }

    @Test
    fun skipStaysInsideTheClip() {
        val driver = FakeDriver()
        val playback = playback(isPlaying = true, positionMs = 50_000).apply { attach(driver) }
        playback.skipBy(SKIP_INTERVAL_MS)
        playback.skipBy(-100_000)
        assertEquals(listOf("seek 60000", "seek 0"), driver.calls)
    }

    @Test
    fun skipButtonsOnlyForClipsOverThirtySeconds() {
        assertFalse(showsSkipButtons(30_000))
        assertTrue(showsSkipButtons(30_001))
    }

    @Test
    fun aReplacedDriverIsNotDetachedByTheOldOne() {
        val old = FakeDriver()
        val new = FakeDriver()
        val playback = VideoPlayback().apply {
            attach(old)
            attach(new)
            detach(old)
        }
        playback.play()
        assertEquals(listOf("play"), new.calls)
    }
}
