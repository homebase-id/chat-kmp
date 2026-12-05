package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopVlcMissingJvmTest {
    private val defaultNative = nativeBackendAvailable
    private val defaultVlc = vlcAvailable

    @AfterTest
    fun restore() {
        nativeBackendAvailable = defaultNative
        vlcAvailable = defaultVlc
    }

    @Test
    fun withoutVlcThePlayerSaysSoOnceThroughItsCallback() {
        nativeBackendAvailable = { false }
        vlcAvailable = { false }
        val missing = AtomicInteger()
        val scene = ImageComposeScene(320, 240) {
            DesktopVideoPlayer(videoPath = "/nowhere.mp4", modifier = Modifier.fillMaxSize(), onVlcMissing = { missing.incrementAndGet() })
        }
        try {
            val deadline = System.currentTimeMillis() + 5_000
            while (missing.get() == 0 && System.currentTimeMillis() < deadline) {
                Snapshot.sendApplyNotifications()
                scene.render(System.nanoTime())
                Thread.sleep(16)
            }
            repeat(5) { Snapshot.sendApplyNotifications(); scene.render(System.nanoTime()); Thread.sleep(16) }
            assertEquals(1, missing.get())
        } finally {
            scene.close()
        }
    }
}
