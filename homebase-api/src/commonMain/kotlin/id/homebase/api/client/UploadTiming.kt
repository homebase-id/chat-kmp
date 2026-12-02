package id.homebase.api.client

import kotlinx.atomicfu.atomic
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * One upload's timeline, for the log: the wait for its first byte, how long its body took, where it stood still
 * longest (a server reading slowly throughout, or not at all for a while), and the wait after it, which the app shows
 * as "Finalizing". Ticks count bytes written to the client's buffers, not the wire; on web Ktor reads the whole body
 * before fetch, so there "written" means buffered. The request's body writer ticks it; its caller reads [sinceBody].
 */
internal class UploadTiming(private val total: Long?, private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    private val start = time.markNow()
    private var firstTick: ComparableTimeMark? = null
    private var last: ComparableTimeMark? = null
    private var sent = 0L
    private var longestPause = Duration.ZERO
    private var pausedAfter = 0L
    private val bodyEnd = atomic<ComparableTimeMark?>(null)

    /** Returns the body's summary on the tick that completes it, else null. */
    fun tick(bytesSent: Long): String? {
        val now = time.markNow()
        val previous = last
        if (previous == null) {
            firstTick = now
        } else if (now - previous > longestPause) {
            longestPause = now - previous
            pausedAfter = sent
        }
        last = now
        sent = bytesSent
        if (total == null || bytesSent < total || !bodyEnd.compareAndSet(null, now)) return null
        val first = firstTick ?: now
        return "first byte after ${first - start}, body of $total bytes written in ${now - first}, " +
            "longest pause $longestPause after $pausedAfter bytes (${pausedAfter * 100 / total.coerceAtLeast(1)}%)"
    }

    fun sinceBody(): Duration? = bodyEnd.value?.elapsedNow()
}
