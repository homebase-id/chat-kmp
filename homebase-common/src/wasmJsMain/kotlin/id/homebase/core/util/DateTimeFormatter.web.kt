package id.homebase.core.util

import kotlin.time.Instant
import kotlinx.datetime.TimeZone


actual fun formatShortDate(instant: Instant): String {
    return formatShortDateJs(instant.toEpochMilliseconds())
}


actual fun formatTime(instant: Instant, zone: TimeZone): String =
    if (zone == TimeZone.currentSystemDefault()) {
        formatTimeJs(instant.toEpochMilliseconds())
    } else {
        formatTimeInZoneJs(instant.toEpochMilliseconds(), zone.id)
    }

actual fun formatMediumDate(instant: Instant): String {
    return formatMediumDateJs(instant.toEpochMilliseconds())
}

actual fun formatMonthYear(instant: Instant): String = formatMonthYearJs(instant.toEpochMilliseconds())

actual fun formatMediumDateNoYear(instant: Instant): String {
    return formatMediumDateNoYearJs(instant.toEpochMilliseconds())
}

actual fun formatLongDateNoYear(instant: Instant): String = formatLongDateNoYearJs(instant.toEpochMilliseconds())

fun formatShortDateJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleDateString();
}"""
)

 fun formatTimeJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleTimeString([], {hour: '2-digit', minute:'2-digit'});
}"""
)

private fun formatTimeInZoneJs(epochMs: Long, zoneId: String): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleTimeString([], {hour: '2-digit', minute:'2-digit', timeZone: zoneId});
}"""
)

fun formatMediumDateJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleDateString([], {year: 'numeric', month: 'short', day: 'numeric'});
}"""
)

fun formatMediumDateNoYearJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleDateString([], {month: 'short', day: 'numeric'});
}"""
)

private fun formatLongDateNoYearJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleDateString([], {month: 'long', day: 'numeric'});
}"""
)

fun formatMonthYearJs(epochMs: Long): String = js(
    """{
        let date = new Date(Number(epochMs));
        return date.toLocaleDateString([], {month: 'short', year: 'numeric'});
}"""
)
