package id.homebase.core.startup

import id.homebase.core.diagnostics.MainThreadWatchdog
import id.homebase.core.diagnostics.ProcessHeartbeat
import id.homebase.core.location.tracking.observeAppForeground
import kotlin.concurrent.Volatile
import kotlin.time.Duration

/**
 * What only an app in the foreground needs, the same on every platform: the main-thread watchdog while it is there,
 * and start-up work nothing waits for, run off the main thread once per process ([DeferredForegroundWork]). A
 * background wake starts none of it. Main thread only.
 */
class ForegroundSession(
    private val heartbeat: ProcessHeartbeat? = null,
    private val deferred: DeferredForegroundWork = DeferredForegroundWork(),
    private val observe: (onChange: (Boolean) -> Unit) -> Unit = ::observeAppForeground,
    private val newWatchdog: () -> MainThreadWatchdog? = { MainThreadWatchdog(heartbeat = heartbeat) },
) {
    private class OncePerProcess(val name: String, val delay: Duration, val job: suspend () -> Unit) {
        @Volatile var done = false
    }

    private val oncePerProcess = mutableListOf<OncePerProcess>()
    private var watchdog: MainThreadWatchdog? = null
    private var foreground: Boolean? = null

    /** Runs [job] the first time the app comes to the foreground, or the next time if it left before [job] ran. */
    fun oncePerProcess(name: String, delay: Duration = Duration.ZERO, job: suspend () -> Unit) {
        oncePerProcess += OncePerProcess(name, delay, job)
    }

    /** Once, at process start: the observer reports the current state at once, then every change. */
    fun start() = observe(::onForegroundChanged)

    /** The first screen is being created: sooner than the observer says so, so a freeze while opening is caught. */
    fun onFirstScreen() = onForegroundChanged(true)

    // Android's observer reports the current state and then replays it to the observer it adds.
    private fun onForegroundChanged(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        heartbeat?.setForeground(foreground)
        if (foreground) {
            if (watchdog == null) watchdog = newWatchdog()?.also { it.start() }
            for (work in oncePerProcess) {
                if (!work.done) deferred.after(work.delay, work.name) { work.job(); work.done = true }
            }
        } else {
            watchdog?.stop()
            watchdog = null
            deferred.dropPending()
        }
    }
}
