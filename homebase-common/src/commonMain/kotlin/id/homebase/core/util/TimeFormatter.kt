package id.homebase.core.util

import androidx.compose.runtime.Composable
import kotlinx.datetime.offsetIn
import id.homebase.resources.MR
import id.homebase.resources.day_friday
import id.homebase.resources.day_monday
import id.homebase.resources.day_saturday
import id.homebase.resources.day_sunday
import id.homebase.resources.day_short_monday
import id.homebase.resources.day_short_tuesday
import id.homebase.resources.day_short_wednesday
import id.homebase.resources.day_short_thursday
import id.homebase.resources.day_short_friday
import id.homebase.resources.day_short_saturday
import id.homebase.resources.day_short_sunday
import id.homebase.resources.day_thursday
import id.homebase.resources.day_tuesday
import id.homebase.resources.day_wednesday
import id.homebase.resources.month_short_jan
import id.homebase.resources.month_short_feb
import id.homebase.resources.month_short_mar
import id.homebase.resources.month_short_apr
import id.homebase.resources.month_short_may
import id.homebase.resources.month_short_jun
import id.homebase.resources.month_short_jul
import id.homebase.resources.month_short_aug
import id.homebase.resources.month_short_sep
import id.homebase.resources.month_short_oct
import id.homebase.resources.month_short_nov
import id.homebase.resources.month_short_dec
import id.homebase.resources.time_ago_days
import id.homebase.resources.time_ago_hours
import id.homebase.resources.time_ago_just_now
import id.homebase.resources.time_ago_minutes
import id.homebase.resources.time_ago_months
import id.homebase.resources.time_ago_weeks
import id.homebase.resources.time_ago_years
import id.homebase.resources.time_just_now
import id.homebase.resources.time_minutes_ago
import id.homebase.resources.time_today
import id.homebase.resources.time_yesterday
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant


@Composable
fun formatTimestamp(timestamp: Instant): String {
    val now = Clock.System.now()
    val diff = now - timestamp

    val nowDate = now.toLocalDateTime(TimeZone.currentSystemDefault()).date
    val timestampDate = timestamp.toLocalDateTime(TimeZone.currentSystemDefault()).date
    val daysDiff = (nowDate.toEpochDays() - timestampDate.toEpochDays())

    return when {
        diff < 1.minutes -> stringResource(MR.string.time_just_now)
        diff < 1.hours -> stringResource(MR.string.time_minutes_ago, diff.inWholeMinutes)
        daysDiff == 0L -> formatTime(timestamp) // Today
        daysDiff == 1L -> stringResource(MR.string.time_yesterday) // Yesterday
        daysDiff < 7 -> {
            val localDateTime = timestamp.toLocalDateTime(TimeZone.currentSystemDefault())
            dayName(localDateTime.dayOfWeek)
        }
        else -> formatShortDate(timestamp)
    }
}

/**
 * "Date-of-the-moment" formatter for feed cards. Resolves to:
 *  - "Today"           if the timestamp lands on the user's current local day
 *  - "Yesterday"       one day prior
 *  - "May 8" / "8 Mai" same calendar year, locale-ordered no-year medium
 *  - "May 8, 2024"     other years, full locale-medium date
 *
 * Distinct from [formatTimestamp] (which is recency-focused: minutes-ago,
 * day-of-week, etc.). Use this when the date itself is the headline.
 */
@Composable
fun formatMomentDate(timestamp: Instant): String {
    val zone = TimeZone.currentSystemDefault()
    val nowDate = Clock.System.now().toLocalDateTime(zone).date
    val tsDate = timestamp.toLocalDateTime(zone).date
    val daysDiff = nowDate.toEpochDays() - tsDate.toEpochDays()

    return when {
        daysDiff == 0L -> stringResource(MR.string.time_today)
        daysDiff == 1L -> stringResource(MR.string.time_yesterday)
        nowDate.year == tsDate.year -> formatMediumDateNoYear(timestamp)
        else -> formatMediumDate(timestamp)
    }
}

/**
 * Forward-looking label for a future moment (e.g. a live-share expiry): the clock time when it
 * lands on the current local day, otherwise a date + clock time (year added only across years).
 * Unlike [formatTimestamp], this never collapses a near-future instant to "Just now".
 */
@Composable
fun formatUntilTime(timestamp: Instant): String {
    val zone = TimeZone.currentSystemDefault()
    val nowDate = Clock.System.now().toLocalDateTime(zone).date
    val tsDate = timestamp.toLocalDateTime(zone).date
    val time = formatTime(timestamp)
    return when {
        nowDate == tsDate -> time
        nowDate.year == tsDate.year -> formatMediumDateNoYear(timestamp) + " " + time
        else -> formatMediumDate(timestamp) + " " + time
    }
}

/** How long ago, in the largest whole unit: "just now", "5 minutes ago" … "2 years ago". */
sealed interface TimeAgo {
    data object JustNow : TimeAgo
    data class Minutes(val count: Int) : TimeAgo
    data class Hours(val count: Int) : TimeAgo
    data class Days(val count: Int) : TimeAgo
    data class Weeks(val count: Int) : TimeAgo
    data class Months(val count: Int) : TimeAgo
    data class Years(val count: Int) : TimeAgo
}

fun timeAgo(elapsedMs: Long): TimeAgo {
    val minutes = elapsedMs / 60_000L
    val hours = minutes / 60
    val days = hours / 24
    return when {
        minutes < 1 -> TimeAgo.JustNow
        hours < 1 -> TimeAgo.Minutes(minutes.toInt())
        days < 1 -> TimeAgo.Hours(hours.toInt())
        days < 7 -> TimeAgo.Days(days.toInt())
        days < 30 -> TimeAgo.Weeks((days / 7).toInt())
        days < 365 -> TimeAgo.Months((days / 30).toInt())
        else -> TimeAgo.Years((days / 365).toInt())
    }
}

/** Relative age of a past instant, for "Last seen …" lines: "just now", "3 hours ago", "5 months ago". */
@Composable
fun formatTimeAgo(timestamp: Instant): String =
    when (val ago = timeAgo((Clock.System.now() - timestamp).inWholeMilliseconds)) {
        TimeAgo.JustNow -> stringResource(MR.string.time_ago_just_now)
        is TimeAgo.Minutes -> pluralStringResource(MR.plurals.time_ago_minutes, ago.count, ago.count)
        is TimeAgo.Hours -> pluralStringResource(MR.plurals.time_ago_hours, ago.count, ago.count)
        is TimeAgo.Days -> pluralStringResource(MR.plurals.time_ago_days, ago.count, ago.count)
        is TimeAgo.Weeks -> pluralStringResource(MR.plurals.time_ago_weeks, ago.count, ago.count)
        is TimeAgo.Months -> pluralStringResource(MR.plurals.time_ago_months, ago.count, ago.count)
        is TimeAgo.Years -> pluralStringResource(MR.plurals.time_ago_years, ago.count, ago.count)
    }

@Composable
fun formatMessageTimestamp(timestamp: Instant): String {
    val now = Clock.System.now()
    val diff = now - timestamp

    return when {
        diff < 1.minutes -> stringResource(MR.string.time_just_now)
        diff < 1.hours -> stringResource(MR.string.time_minutes_ago, diff.inWholeMinutes)
       else -> formatTime(timestamp)
    }
}

@Composable
fun dayName(dayOfWeek: DayOfWeek): String = stringResource(
    when (dayOfWeek) {
        DayOfWeek.MONDAY -> MR.string.day_monday
        DayOfWeek.TUESDAY -> MR.string.day_tuesday
        DayOfWeek.WEDNESDAY -> MR.string.day_wednesday
        DayOfWeek.THURSDAY -> MR.string.day_thursday
        DayOfWeek.FRIDAY -> MR.string.day_friday
        DayOfWeek.SATURDAY -> MR.string.day_saturday
        DayOfWeek.SUNDAY -> MR.string.day_sunday
    },
)

@Composable
fun dayShortName(dayOfWeek: DayOfWeek): String = stringResource(
    when (dayOfWeek) {
        DayOfWeek.MONDAY -> MR.string.day_short_monday
        DayOfWeek.TUESDAY -> MR.string.day_short_tuesday
        DayOfWeek.WEDNESDAY -> MR.string.day_short_wednesday
        DayOfWeek.THURSDAY -> MR.string.day_short_thursday
        DayOfWeek.FRIDAY -> MR.string.day_short_friday
        DayOfWeek.SATURDAY -> MR.string.day_short_saturday
        DayOfWeek.SUNDAY -> MR.string.day_short_sunday
    },
)

@Composable
fun monthShortName(month: Month): String = stringResource(
    when (month) {
        Month.JANUARY -> MR.string.month_short_jan
        Month.FEBRUARY -> MR.string.month_short_feb
        Month.MARCH -> MR.string.month_short_mar
        Month.APRIL -> MR.string.month_short_apr
        Month.MAY -> MR.string.month_short_may
        Month.JUNE -> MR.string.month_short_jun
        Month.JULY -> MR.string.month_short_jul
        Month.AUGUST -> MR.string.month_short_aug
        Month.SEPTEMBER -> MR.string.month_short_sep
        Month.OCTOBER -> MR.string.month_short_oct
        Month.NOVEMBER -> MR.string.month_short_nov
        Month.DECEMBER -> MR.string.month_short_dec
    },
)

/** [zone]'s offset at [at], as `GMT±H` or `GMT±H:MM`. */
fun offsetLabel(at: Instant, zone: TimeZone): String {
    val totalMinutes = at.offsetIn(zone).totalSeconds / 60
    val sign = if (totalMinutes < 0) "-" else "+"
    val absMin = kotlin.math.abs(totalMinutes)
    val hours = absMin / 60
    val mins = absMin % 60
    return if (mins == 0) "GMT$sign$hours"
    else "GMT$sign$hours:${mins.toString().padStart(2, '0')}"
}
