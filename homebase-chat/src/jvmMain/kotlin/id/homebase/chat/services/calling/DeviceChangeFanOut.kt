package id.homebase.chat.services.calling

import co.touchlab.kermit.Logger
import dev.onvoid.webrtc.media.Device
import dev.onvoid.webrtc.media.DeviceChangeListener
import dev.onvoid.webrtc.media.MediaDevices
import java.util.concurrent.CopyOnWriteArraySet

// webrtc-java's device hot-plug monitor, attached once per process and never detached: the native detach can spin or SIGSEGV.
class DeviceChangeFanOut internal constructor(private val attach: (DeviceChangeListener) -> Unit) {
    private val followers = CopyOnWriteArraySet<() -> Unit>()
    private var attached = false

    private val listener = object : DeviceChangeListener {
        override fun deviceConnected(device: Device?) = changed()
        override fun deviceDisconnected(device: Device?) = changed()
    }

    private fun changed() = followers.forEach { guardNative("deviceChange", {}) { it() } }

    /** [onChange] runs on every device change until the result is closed; null when hot-plug is unavailable. */
    @Synchronized
    internal fun follow(onChange: () -> Unit): AutoCloseable? {
        if (!attached) {
            // Hot-plug needs the platform device monitor (PulseAudio on Linux, which webrtc-java reports as java.lang.Error).
            attached = runCatching { attach(listener) }
                .onFailure { Logger.w(it, "WebRtcJava") { "device hot-plug unavailable, the pickers will not follow device changes" } }
                .isSuccess
            if (!attached) return null
        }
        // Its own entry, so closing one subscription can't drop another for the same callback.
        val entry: () -> Unit = { onChange() }
        followers += entry
        return AutoCloseable { followers -= entry }
    }

    internal val followerCount: Int get() = followers.size

    companion object {
        internal val host = DeviceChangeFanOut(MediaDevices::addDeviceChangeListener)
    }
}
