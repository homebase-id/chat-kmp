package id.homebase.core.diagnostics

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * Logs the main-thread hitches that make the UI stutter, far below [MainThreadWatchdog]'s 4 s: a timer on the main
 * dispatcher ticks every [tickMs], and a tick that runs [hitchMs] or more late is a hitch. Every [windowMs] with at
 * least one hitch writes one line: how many, the worst and the total. The same on all four platforms; on web the
 * hitch is seen after it ends, since the timer shares the page's one thread. Start it only in the foreground: a
 * suspended app's late tick is not a hitch.
 */
class FrameHitchMonitor(
    private val tickMs: Long = 16,
    private val hitchMs: Long = 50,
    private val windowMs: Long = 10_000,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val nowMs: () -> Long = TimeSource.Monotonic.markNow().let { start -> { start.elapsedNow().inWholeMilliseconds } },
    private val log: (String) -> Unit = { Logger.w(tag = "FrameHitch") { it } },
) {
    private val scope = CoroutineScope(Job() + mainDispatcher)

    fun start() {
        scope.launch {
            val tally = HitchTally(hitchMs)
            var windowStart = nowMs()
            while (isActive) {
                val before = nowMs()
                delay(tickMs)
                val now = nowMs()
                tally.record(now - before - tickMs)
                if (now - windowStart >= windowMs) {
                    tally.drain(now - windowStart)?.let(log)
                    windowStart = now
                }
            }
        }
    }

    fun stop() = scope.cancel()
}

internal class HitchTally(private val hitchMs: Long) {
    private var count = 0
    private var worstMs = 0L
    private var totalMs = 0L

    fun record(lateMs: Long) {
        if (lateMs < hitchMs) return
        count++
        totalMs += lateMs
        worstMs = maxOf(worstMs, lateMs)
    }

    fun drain(windowMs: Long): String? {
        if (count == 0) return null
        return "hitches=$count worst=${worstMs}ms total=${totalMs}ms in ${windowMs / 1000}s (main thread ${hitchMs}ms+ late)"
            .also {
                count = 0
                worstMs = 0
                totalMs = 0
            }
    }
}
