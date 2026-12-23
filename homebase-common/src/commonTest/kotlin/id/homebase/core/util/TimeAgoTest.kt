package id.homebase.core.util

import kotlin.test.Test
import kotlin.test.assertEquals

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

class TimeAgoTest {
    @Test
    fun picksTheLargestWholeUnit() {
        assertEquals(TimeAgo.JustNow, timeAgo(59_999))
        assertEquals(TimeAgo.Minutes(1), timeAgo(MINUTE))
        assertEquals(TimeAgo.Minutes(59), timeAgo(HOUR - 1))
        assertEquals(TimeAgo.Hours(1), timeAgo(HOUR))
        assertEquals(TimeAgo.Hours(23), timeAgo(DAY - 1))
        assertEquals(TimeAgo.Days(1), timeAgo(DAY))
        assertEquals(TimeAgo.Days(6), timeAgo(7 * DAY - 1))
        assertEquals(TimeAgo.Weeks(1), timeAgo(7 * DAY))
        assertEquals(TimeAgo.Weeks(4), timeAgo(30 * DAY - 1))
        assertEquals(TimeAgo.Months(1), timeAgo(30 * DAY))
        assertEquals(TimeAgo.Months(5), timeAgo(173 * DAY))
        assertEquals(TimeAgo.Months(12), timeAgo(365 * DAY - 1))
        assertEquals(TimeAgo.Years(1), timeAgo(365 * DAY))
    }

    @Test
    fun aClockAheadOfOursReadsAsJustNow() {
        assertEquals(TimeAgo.JustNow, timeAgo(-5 * MINUTE))
    }
}
