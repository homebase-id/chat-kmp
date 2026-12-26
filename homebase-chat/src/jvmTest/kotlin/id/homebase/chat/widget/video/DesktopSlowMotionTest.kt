package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** [VideoPlayback]'s speed, on the players the desktop app really uses. */
class DesktopSlowMotionTest {

    private val video = File(javaClass.classLoader.getResource("spike-video/h264.mp4")!!.toURI()).absolutePath

    @Test
    fun theNativePlayerKeepsSlowMotion() {
        assumeTrue(nativeBackendAvailable())
        staysSlow { playback, modifier -> NativeAvPlayer(video, null, modifier, showControls = false, muted = true, onUnplayable = {}, playback = playback) }
    }

    @Test
    fun vlcKeepsSlowMotion() {
        assumeTrue(vlcAvailable())
        val native = nativeBackendAvailable
        nativeBackendAvailable = { false }
        try {
            staysSlow { playback, modifier -> DesktopVideoPlayer(video, modifier, showControls = false, muted = true, playback = playback) }
        } finally {
            nativeBackendAvailable = native
        }
    }

    private fun staysSlow(player: @Composable (VideoPlayback, Modifier) -> Unit) {
        val playback = VideoPlayback()
        val scene = ImageComposeScene(320, 240) { player(playback, Modifier.fillMaxSize()) }
        fun run(ms: Long) {
            val end = System.nanoTime() + ms * 1_000_000
            while (System.nanoTime() < end) {
                Snapshot.sendApplyNotifications()
                scene.render(System.nanoTime())
                Thread.sleep(10)
            }
        }
        // After a seek VLC takes a second to say where it is, and then does so every 250 ms.
        fun speed(): Double {
            run(1_500)
            val from = playback.positionMs
            val at = System.nanoTime()
            run(2_000)
            return (playback.positionMs - from) / ((System.nanoTime() - at) / 1e6)
        }
        fun assertSlow(what: String) = speed().let { assertTrue(it in 0.35..0.65, "$what: ${"%.2f".format(it)}×") }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (playback.positionMs == 0L && System.currentTimeMillis() < deadline) run(50)
            assertTrue(playback.takesSpeed)

            playback.toggleSlowMotion()
            assertSlow("chosen while playing")

            playback.seekTo(200)
            assertSlow("after a seek")

            playback.pause()
            run(500)
            val paused = playback.positionMs
            playback.toggleSlowMotion()
            run(300)
            playback.toggleSlowMotion()
            run(700)
            assertTrue(playback.positionMs - paused < 60 && !playback.isPlaying, "a paused video started: ${playback.positionMs - paused} ms")

            playback.seekTo(200)
            playback.play()
            assertSlow("after a pause")
        } finally {
            scene.close()
        }
    }
}
