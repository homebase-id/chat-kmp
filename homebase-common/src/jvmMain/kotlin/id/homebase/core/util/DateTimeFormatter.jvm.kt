package id.homebase.core.util

import java.text.DateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaZoneId
import kotlin.time.toJavaInstant

actual fun formatShortDate(instant: Instant): String {
    val date = Date.from(instant.toJavaInstant())
    return DateFormat.getDateInstance(DateFormat.SHORT, Locale.getDefault()).format(date)
}

actual fun formatTime(instant: Instant, zone: TimeZone): String {
    val date = Date.from(instant.toJavaInstant())
    return DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault())
        .apply { timeZone = java.util.TimeZone.getTimeZone(zone.toJavaZoneId()) }
        .format(date)
}

actual fun formatMediumDate(instant: Instant): String {
    val date = Date.from(instant.toJavaInstant())
    return DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(date)
}

actual fun formatMonthYear(instant: Instant): String =
    java.time.format.DateTimeFormatter.ofLocalizedPattern("yMMM")
        .withLocale(Locale.getDefault())
        .format(instant.toJavaInstant().atZone(ZoneId.systemDefault()))

actual fun formatMediumDateNoYear(instant: Instant): String = formatNoYear(instant, "MMMd")

actual fun formatLongDateNoYear(instant: Instant): String = formatNoYear(instant, "MMMMd")

private fun formatNoYear(instant: Instant, template: String): String =
    java.time.format.DateTimeFormatter.ofLocalizedPattern(template)
        .withLocale(Locale.getDefault())
        .format(instant.toJavaInstant().atZone(ZoneId.systemDefault()))
