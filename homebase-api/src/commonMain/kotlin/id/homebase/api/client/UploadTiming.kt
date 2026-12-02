package id.homebase.api.client

import kotlinx.atomicfu.atomic
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * One upload's timeline, for the log: the wait for its first byte, how long its body took, where it stood still
 * longest (a server reading slowly throughout, or not at all for a while), and the wait after it, which the app shows
 * as "Finalizing". Ticks count bytes written to the client's buffers, not the wire. Only OkHttp (Android, desktop)
 * reads the body once connected; iOS and web read it while the request is built, so there connecting shows up as a
 * pause or not at all. The request's body writer ticks it; the stall watchdog and the caller read it.
 */
internal class UploadTiming(private val total: Long?, private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    private val start = time.markNow()
    private var firstTick: ComparableTimeMark? = null
    private var last: ComparableTimeMark? = null
    private val sentBytes = atomic(0L)
    val sent: Long get() = sentBytes.value
    private var longestPause = Duration.ZERO
    private var pausedAfter = 0L
    private val bodyEnd = atomic<ComparableTimeMark?>(null)

    /** Returns what to log: the body's summary on the tick that completes it, and a restart; else null. */
    fun tick(bytesSent: Long): String? {
        val now = time.markNow()
        val restarted = sent.takeIf { bytesSent < it }
        if (restarted != null) {
            // OkHttp re-sends a body after a dropped connection or a 408; the new attempt gets its own timeline.
            firstTick = null
            last = null
            longestPause = Duration.ZERO
            pausedAfter = 0L
            bodyEnd.value = null
        }
        val previous = last
        if (previous == null) {
            firstTick = now
        } else if (now - previous > longestPause) {
            longestPause = now - previous
            pausedAfter = sent
        }
        last = now
        sentBytes.value = bytesSent
        val summary = if (total == null || bytesSent < total || !bodyEnd.compareAndSet(null, now)) null else {
            val first = firstTick ?: now
            "first byte after ${first - start}, body of $total bytes written in ${now - first}, " +
                "longest pause $longestPause after $pausedAfter bytes (${pausedAfter * 100 / total.coerceAtLeast(1)}%)"
        }
        return listOfNotNull(restarted?.let { "body restarted after $it bytes" }, summary).joinToString("; ").ifEmpty { null }
    }

    fun sinceBody(): Duration? = bodyEnd.value?.elapsedNow()
}
