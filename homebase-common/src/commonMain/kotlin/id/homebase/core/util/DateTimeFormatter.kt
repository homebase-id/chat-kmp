package id.homebase.core.util

import kotlin.time.Instant
import kotlinx.datetime.TimeZone

/** [instant] as the locale's short numeric date in the device time zone, e.g. "5/8/26" or "08.05.2026". Never blank. */
expect fun formatShortDate(instant: Instant): String

/** [instant] as the locale's short time on [zone]'s clock (the device's by default), e.g. "3:07 PM" or "15.07". Never blank. */
expect fun formatTime(instant: Instant, zone: TimeZone = TimeZone.currentSystemDefault()): String

/** Whether [formatTime] prints a 24-hour clock, so a time picker can match the labels around it. */
fun uses24HourClock(): Boolean =
    formatTime(Instant.fromEpochSeconds(13 * 3600L), TimeZone.UTC).mapNotNull { it.digitToIntOrNull() }.take(2) == listOf(1, 3)

/**
 * Locale-aware medium date, e.g. "May 8, 2026" / "8 May 2026" / "8. Mai 2026".
 * Use for absolute dates in feed cards / lists where year is meaningful.
 */
expect fun formatMediumDate(instant: Instant): String

/**
 * Locale-aware month + day with no year, e.g. "May 8" / "8 May" / "8. Mai".
 * Use when the year is implied (current year). All platforms honor the locale's day/month ordering.
 */
expect fun formatMediumDateNoYear(instant: Instant): String

/**
 * Locale-aware full month + day with no year, e.g. "January 28" / "28 January" / "28. januar", in the device time zone.
 * Use inside a sentence. All platforms honor the locale's day/month ordering. Never blank.
 */
expect fun formatLongDateNoYear(instant: Instant): String

/**
 * Locale-aware short month and year of [instant] in the device time zone, e.g. "Mar 2019" / "mar. 2019" /
 * "März 2019". All platforms honor the locale's order and month form. Never blank.
 */
expect fun formatMonthYear(instant: Instant): String

fun formateDateTime(instant: Instant): String {
    return formatShortDate(instant) + " " + formatTime(instant)
}