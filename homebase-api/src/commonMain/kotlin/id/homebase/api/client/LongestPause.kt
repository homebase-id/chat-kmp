package id.homebase.api.client

import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Where an upload's progress stood still longest, from its start: tells a server that reads slowly throughout from
 * one that doesn't read at all for a while. Ticks come from one request's progress callback, one at a time.
 */
internal class LongestPause(private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    private var last = time.markNow()
    var longest: Duration = Duration.ZERO
        private set
    var after: Long = 0L
        private set

    /** A progress tick, [sentBefore] being the bytes the previous tick reported. */
    fun tick(sentBefore: Long) {
        val now = time.markNow()
        val pause = now - last
        last = now
        if (pause > longest) {
            longest = pause
            after = sentBefore
        }
    }

    fun describe(total: Long): String =
        "longest pause $longest after $after bytes (${if (total > 0) after * 100 / total else 0}%)"
}
