package id.homebase.chat.services.calling

import co.touchlab.kermit.Logger
import dev.onvoid.webrtc.media.Device
import dev.onvoid.webrtc.media.DeviceChangeListener
import dev.onvoid.webrtc.media.MediaDevices
import java.util.concurrent.CopyOnWriteArraySet

/**
 * webrtc-java's device hot-plug monitor, attached once for the process and never detached: its native detach could
 * spin and, left running past an engine's close, crashed (SIGSEGV in DeviceManager::detachHotplugListener). Each
 * engine follows it on the Kotlin side, so closing one touches no native code.
 */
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
        followers += onChange
        return AutoCloseable { followers -= onChange }
    }

    internal val followerCount: Int get() = followers.size

    companion object {
        internal val host = DeviceChangeFanOut(MediaDevices::addDeviceChangeListener)
    }
}
