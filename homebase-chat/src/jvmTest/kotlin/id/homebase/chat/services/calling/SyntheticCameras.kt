package id.homebase.chat.services.calling

import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.onvoid.webrtc.media.video.CustomVideoSource
import dev.onvoid.webrtc.media.video.NativeI420Buffer
import dev.onvoid.webrtc.media.video.VideoFrame
import java.util.concurrent.CopyOnWriteArrayList

/** Cameras for real webrtc-java engines in tests: frames pushed from a thread, never the host's own webcam. */
internal class SyntheticCameras : AutoCloseable {
    val opened = CopyOnWriteArrayList<CustomVideoSource>()
    @Volatile private var running = true
    private val pump = Thread({
        while (running) {
            for (source in opened) {
                val frame = VideoFrame(NativeI420Buffer.allocate(320, 240), System.nanoTime())
                runCatching { source.pushFrame(frame) }
                frame.release()
            }
            Thread.sleep(33)
        }
    }, "test-cameras").apply { isDaemon = true; start() }

    fun factory() = CallEngineFactory { stun ->
        WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule(), cameraSource = { CustomVideoSource().also { opened += it } })
    }

    override fun close() {
        running = false
        pump.join(1_000)
    }
}
