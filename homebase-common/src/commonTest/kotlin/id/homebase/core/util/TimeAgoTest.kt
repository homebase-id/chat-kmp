package id.homebase.core.util

import id.homebase.resources.MR
import id.homebase.resources.time_ago_days
import id.homebase.resources.time_ago_hours
import id.homebase.resources.time_ago_minutes
import id.homebase.resources.time_ago_months
import id.homebase.resources.time_ago_weeks
import id.homebase.resources.time_ago_years
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

class TimeAgoTest {
    @Test
    fun picksTheLargestWholeUnit() {
        assertNull(timeAgo(59_999))
        assertEquals(MR.plurals.time_ago_minutes to 1, timeAgo(MINUTE))
        assertEquals(MR.plurals.time_ago_minutes to 59, timeAgo(HOUR - 1))
        assertEquals(MR.plurals.time_ago_hours to 1, timeAgo(HOUR))
        assertEquals(MR.plurals.time_ago_hours to 23, timeAgo(DAY - 1))
        assertEquals(MR.plurals.time_ago_days to 1, timeAgo(DAY))
        assertEquals(MR.plurals.time_ago_days to 6, timeAgo(7 * DAY - 1))
        assertEquals(MR.plurals.time_ago_weeks to 1, timeAgo(7 * DAY))
        assertEquals(MR.plurals.time_ago_weeks to 4, timeAgo(30 * DAY - 1))
        assertEquals(MR.plurals.time_ago_months to 1, timeAgo(30 * DAY))
        assertEquals(MR.plurals.time_ago_months to 5, timeAgo(173 * DAY))
        assertEquals(MR.plurals.time_ago_months to 12, timeAgo(365 * DAY - 1))
        assertEquals(MR.plurals.time_ago_years to 1, timeAgo(365 * DAY))
    }

    @Test
    fun aClockAheadOfOursReadsAsJustNow() {
        assertNull(timeAgo(-5 * MINUTE))
    }
}
