package id.homebase.chat.groodle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

class GroodleTimesTest {
    private val today = LocalDate(2026, 12, 24)
    private fun utcMidnight(date: LocalDate) = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    @Test
    fun daysBeforeTodayAreNotSelectable() {
        assertFalse(isSelectableSlotDay(utcMidnight(LocalDate(2026, 12, 23)), today))
        assertFalse(isSelectableSlotDay(utcMidnight(LocalDate(2025, 12, 31)), today))
    }

    @Test
    fun todayAndLaterAreSelectable() {
        assertTrue(isSelectableSlotDay(utcMidnight(today), today))
        assertTrue(isSelectableSlotDay(utcMidnight(LocalDate(2027, 1, 1)), today))
    }

    @Test
    fun draftSlotStartReadsTheWallClockInTheChosenZone() {
        val start = draftSlotStart(today, LocalTime(9, 30), TimeZone.of("Asia/Kolkata"))
        assertEquals("2026-12-24T04:00:00Z", start.toString())
    }
}
