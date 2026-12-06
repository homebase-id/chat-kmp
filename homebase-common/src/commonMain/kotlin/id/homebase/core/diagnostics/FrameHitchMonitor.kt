package id.homebase.core.diagnostics

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The developer menu's "Log UI hitches"; off by default, as the timer wakes the main thread ~60 times a second. */
internal val frameHitchLogging = MutableStateFlow(false)

/**
 * Logs main-thread hitches, a timer tick on the main dispatcher [hitchMs] or more late, one line per [windowMs] that
 * had any, while [enabled]. Foreground only: a suspended app's late tick is not a hitch.
 */
class FrameHitchMonitor(
    private val tickMs: Long = 16,
    private val hitchMs: Long = 50,
    private val windowMs: Long = 10_000,
    private val enabled: StateFlow<Boolean> = frameHitchLogging,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val nowMs: () -> Long = monotonicMsClock(),
    private val log: (String) -> Unit = { Logger.i(tag = "FrameHitch") { it } },
) {
    private val scope = CoroutineScope(Job() + mainDispatcher)

    fun start() {
        scope.launch {
            enabled.collectLatest { if (it) measure() }
        }
    }

    private suspend fun measure() {
        var tally = HitchTally(hitchMs)
        var windowStart = nowMs()
        var before = windowStart
        while (true) {
            delay(tickMs)
            val now = nowMs()
            tally.record(now - before - tickMs)
            before = now
            if (now - windowStart >= windowMs) {
                tally.line()?.let(log)
                tally = HitchTally(hitchMs)
                windowStart = now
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

    fun line(): String? = if (count == 0) null else "hitches=$count worst=${worstMs}ms total=${totalMs}ms"
}
