package id.homebase.core.util

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class MediumDateNoYearTest {
    private val originalLocale = Locale.getDefault()

    @AfterTest
    fun restoreLocale() = Locale.setDefault(originalLocale)

    private fun format(
        locale: Locale,
        date: LocalDate = LocalDate.of(2026, 5, 8),
        formatter: (Instant) -> String = ::formatMediumDateNoYear,
    ): String {
        Locale.setDefault(locale)
        val instant = Instant.fromEpochMilliseconds(
            date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )
        return formatter(instant)
    }

    @Test
    fun usIsMonthFirst() = assertEquals("May 8", format(Locale.US))

    @Test
    fun germanIsDayFirst() = assertEquals("8. Mai", format(Locale.GERMANY))

    @Test
    fun danishIsDayFirst() = assertEquals("8. maj", format(Locale.of("da", "DK")))

    @Test
    fun theLongFormSpellsTheMonthOut() {
        fun january(locale: Locale) = format(locale, LocalDate.of(2027, 1, 28), ::formatLongDateNoYear)
        assertEquals("January 28", january(Locale.US))
        assertEquals("28 January", january(Locale.UK))
        assertEquals("28. januar", january(Locale.of("da", "DK")))
    }
}
