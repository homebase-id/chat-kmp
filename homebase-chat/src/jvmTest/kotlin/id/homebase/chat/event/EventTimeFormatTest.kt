package id.homebase.chat.event

import id.homebase.core.util.uses24HourClock
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

class EventTimeFormatTest {
    private val originalLocale = Locale.getDefault()
    private val tz = TimeZone.of("Europe/Copenhagen")
    private val afternoon = LocalDateTime(2026, 12, 25, 15, 48)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(originalLocale)

    private fun normalized(s: String) = s.replace('\u202F', ' ').replace('\u00A0', ' ')

    @Test
    fun eventTimeIsTwelveHourInAUsLocale() {
        Locale.setDefault(Locale.US)
        assertEquals("3:48 PM", normalized(formatEventTime(afternoon)))
    }

    @Test
    fun eventTimeIsTwentyFourHourInAGermanLocale() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("15:48", formatEventTime(afternoon))
    }

    @Test
    fun aTimeInADstGapPrintsAsPicked() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("02:30", formatEventTime(LocalDateTime(2026, 3, 29, 2, 30)))
    }

    @Test
    fun zonePickerClockFollowsTheLocale() {
        Locale.setDefault(Locale.US)
        assertEquals("3:48 PM", normalized(currentTimeInZone(tz.id, afternoon.toInstant(tz))))
    }

    @Test
    fun thePickerClockMatchesTheLabels() {
        Locale.setDefault(Locale.US)
        assertFalse(uses24HourClock())
        Locale.setDefault(Locale.GERMANY)
        assertTrue(uses24HourClock())
    }
}
