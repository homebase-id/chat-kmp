package id.homebase.api.client

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * One upload's timeline, for the log: how long its body took, where its progress stood still longest (a server reading
 * slowly throughout, or not at all for a while), and how long the answer took after the last byte, which the app
 * shows as "Finalizing". One request's progress callback ticks it, one tick at a time.
 */
internal class UploadTiming(private val total: Long?, private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    private val start = time.markNow()
    private var last = start
    private var sent = 0L
    private var longestPause = Duration.ZERO
    private var pausedAfter = 0L
    private var bodyEnd: ComparableTimeMark? = null

    /** Records a progress tick; returns the body's summary on the tick that completes it, else null. */
    fun tick(bytesSent: Long): String? {
        val now = time.markNow()
        val pause = now - last
        last = now
        if (pause > longestPause) {
            longestPause = pause
            pausedAfter = sent
        }
        sent = bytesSent
        if (total == null || bytesSent < total || bodyEnd != null) return null
        bodyEnd = now
        return "body of $total bytes sent in ${now - start}, longest pause $longestPause after $pausedAfter bytes " +
            "(${pausedAfter * 100 / total.coerceAtLeast(1)}%)"
    }

    fun answered(): String? = bodyEnd?.let { "answered ${it.elapsedNow()} after the last byte" }
}
