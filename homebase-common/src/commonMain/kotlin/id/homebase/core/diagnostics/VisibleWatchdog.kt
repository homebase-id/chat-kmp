package id.homebase.core.diagnostics

/**
 * One [MainThreadWatchdog] while the app is on screen, on every platform: nothing can freeze visibly otherwise, and its
 * once-a-second tick kept background wakes and a locked screen busy. Main thread only.
 */
class VisibleWatchdog(private val heartbeat: ProcessHeartbeat? = null) {
    private var running: MainThreadWatchdog? = null

    fun onVisible() {
        if (running == null) running = MainThreadWatchdog(heartbeat = heartbeat).also { it.start() }
    }

    fun onHidden() {
        running?.stop()
        running = null
    }
}
