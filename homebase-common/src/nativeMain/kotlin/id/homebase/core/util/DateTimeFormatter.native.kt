package id.homebase.core.util

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toNSDate
import kotlinx.datetime.toNSTimeZone
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import kotlin.time.Instant

actual fun formatShortDate(instant: Instant): String {
    val formatter = NSDateFormatter().apply {
        dateStyle = NSDateFormatterShortStyle
        timeStyle = NSDateFormatterNoStyle
    }
    return formatter.stringFromDate(instant.toNSDate())
}

actual fun formatTime(instant: Instant, zone: TimeZone): String {
    val formatter = NSDateFormatter().apply {
        dateStyle = NSDateFormatterNoStyle
        timeStyle = NSDateFormatterShortStyle
        timeZone = zone.toNSTimeZone()
    }
    return formatter.stringFromDate(instant.toNSDate())
}

actual fun formatMediumDate(instant: Instant): String {
    val formatter = NSDateFormatter().apply {
        dateStyle = NSDateFormatterMediumStyle
        timeStyle = NSDateFormatterNoStyle
    }
    return formatter.stringFromDate(instant.toNSDate())
}

actual fun formatMonthYear(instant: Instant): String = formatTemplate(instant, "yMMM")

actual fun formatMediumDateNoYear(instant: Instant): String = formatTemplate(instant, "MMMd")

actual fun formatLongDateNoYear(instant: Instant): String = formatTemplate(instant, "MMMMd")

private fun formatTemplate(instant: Instant, template: String): String {
    val formatter = NSDateFormatter().apply {
        // Skeleton template: NSDateFormatter rearranges into the locale's
        // preferred ordering (e.g. "MMM d" → "d MMM" in fr).
        setLocalizedDateFormatFromTemplate(template)
    }
    return formatter.stringFromDate(instant.toNSDate())
}