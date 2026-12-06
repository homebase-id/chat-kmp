package id.homebase.core.startup

import co.touchlab.kermit.Logger
import id.homebase.core.diagnostics.FrameHitchMonitor
import id.homebase.core.diagnostics.MainThreadWatchdog
import id.homebase.core.diagnostics.ProcessHeartbeat
import id.homebase.core.diagnostics.mainThreadWatchdogWorks
import id.homebase.core.location.tracking.appBackgroundIsReported
import id.homebase.core.location.tracking.observeAppForeground
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.Volatile
import kotlin.time.Duration

/**
 * What only an app in the foreground needs, the same on every platform: the main-thread watchdog and the hitch
 * monitor while it is there, and start-up work nothing waits for, run off the main thread once per process
 * ([DeferredForegroundWork]). A background wake starts none of it. Main thread only.
 */
class ForegroundSession(
    private val heartbeat: ProcessHeartbeat? = null,
    hitchLogging: StateFlow<Boolean> = MutableStateFlow(false),
    private val deferred: DeferredForegroundWork = DeferredForegroundWork(),
    private val observe: (onChange: (Boolean) -> Unit) -> Unit = ::observeAppForeground,
    private val newWatchdog: () -> MainThreadWatchdog? = {
        if (mainThreadWatchdogWorks) MainThreadWatchdog(heartbeat = heartbeat) else null
    },
    // Where hiding the app isn't reported, a throttled timer would read as hitches.
    private val newHitchMonitor: () -> FrameHitchMonitor? = {
        if (appBackgroundIsReported) FrameHitchMonitor(enabled = hitchLogging) else null
    },
) {
    private class OncePerProcess(val name: String, val delay: Duration, val job: suspend () -> Unit) {
        @Volatile var done = false
    }

    private val oncePerProcess = mutableListOf<OncePerProcess>()
    private var watchdog: MainThreadWatchdog? = null
    private var hitchMonitor: FrameHitchMonitor? = null
    private var foreground: Boolean? = null

    /** Runs [job] the first time the app comes to the foreground, or the next time if it left before [job] ran. */
    fun oncePerProcess(name: String, delay: Duration = Duration.ZERO, job: suspend () -> Unit) {
        oncePerProcess += OncePerProcess(name, delay, job)
    }

    /** Once, at process start: the observer reports the current state at once, then every change. */
    fun start() {
        // Before the first beat overwrites it: a background launch must not hide a process that froze on screen.
        heartbeat?.postMortem()?.let { Logger.w(tag = "MainThreadWatchdog") { it } }
        observe(::onForegroundChanged)
    }

    /** The first screen is being created: sooner than the observer says so, so a freeze while opening is caught. */
    fun onFirstScreen() = onForegroundChanged(true)

    // Android's observer reports the current state and then replays it to the observer it adds.
    private fun onForegroundChanged(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        // Stopped first, so no beat of the watchdog's lands after the background one.
        if (!foreground) {
            watchdog?.stop()
            watchdog = null
            hitchMonitor?.stop()
            hitchMonitor = null
        }
        heartbeat?.setForeground(foreground)
        if (foreground) {
            watchdog = newWatchdog()?.also { it.start() }
            hitchMonitor = newHitchMonitor()?.also { it.start() }
            for (work in oncePerProcess) {
                if (!work.done) deferred.after(work.delay, work.name) {
                    // A blocking job outlives its cancellation: a quick return can queue it while it still runs.
                    if (!work.done) {
                        work.job()
                        work.done = true
                    }
                }
            }
        } else {
            deferred.dropPending()
        }
    }
}
