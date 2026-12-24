package id.homebase.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.delay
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
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Instant

internal val LocalClock = staticCompositionLocalOf<Clock> { Clock.System }

/**
 * [of] the clock, re-read on each minute boundary so a label left on screen follows the time; the caller
 * recomposes only when [of]'s result changes.
 */
@Composable
private fun <T> clockValue(vararg keys: Any?, of: (now: Instant) -> T): T {
    val clock = LocalClock.current
    val now = produceState(clock.now(), clock) {
        while (true) {
            delay(60_000 - value.toEpochMilliseconds().mod(60_000L))
            value = clock.now()
        }
    }
    return remember(now, *keys) { derivedStateOf { of(now.value) } }.value
}

/** Whole minutes (capped at 60) and local calendar days (capped at 7) from [timestamp] to [now]. */
private fun ageOf(now: Instant, timestamp: Instant): Pair<Long, Long> {
    val zone = TimeZone.currentSystemDefault()
    val days = now.toLocalDateTime(zone).date.toEpochDays() - timestamp.toLocalDateTime(zone).date.toEpochDays()
    return (now - timestamp).inWholeMinutes.coerceAtMost(60) to days.coerceAtMost(7)
}

@Composable
fun formatTimestamp(timestamp: Instant): String {
    val (minutes, days) = clockValue(timestamp) { ageOf(it, timestamp) }
    return when {
        minutes < 1 -> stringResource(MR.string.time_just_now)
        minutes < 60 -> stringResource(MR.string.time_minutes_ago, minutes)
        days == 0L -> formatTime(timestamp) // Today
        days == 1L -> stringResource(MR.string.time_yesterday) // Yesterday
        days < 7 -> {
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
    val nowDate = clockValue(zone) { it.toLocalDateTime(zone).date }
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
    val nowDate = clockValue(zone) { it.toLocalDateTime(zone).date }
    val tsDate = timestamp.toLocalDateTime(zone).date
    val time = formatTime(timestamp)
    return when {
        nowDate == tsDate -> time
        nowDate.year == tsDate.year -> formatMediumDateNoYear(timestamp) + " " + time
        else -> formatMediumDate(timestamp) + " " + time
    }
}

/** Null means just now. */
internal fun timeAgo(elapsedMs: Long): Pair<PluralStringResource, Int>? {
    val minutes = elapsedMs / 60_000L
    val hours = minutes / 60
    val days = hours / 24
    return when {
        minutes < 1 -> null
        hours < 1 -> MR.plurals.time_ago_minutes to minutes.toInt()
        days < 1 -> MR.plurals.time_ago_hours to hours.toInt()
        days < 7 -> MR.plurals.time_ago_days to days.toInt()
        days < 30 -> MR.plurals.time_ago_weeks to (days / 7).toInt()
        days < 365 -> MR.plurals.time_ago_months to (days / 30).toInt()
        else -> MR.plurals.time_ago_years to (days / 365).toInt()
    }
}

@Composable
fun formatTimeAgo(timestamp: Instant): String {
    // Ticks so a screen left open keeps aging the label instead of freezing at its first value.
    val now by produceState(Clock.System.now()) {
        while (true) {
            delay(30_000)
            value = Clock.System.now()
        }
    }
    return timeAgo((now - timestamp).inWholeMilliseconds)
        ?.let { (plural, count) -> pluralStringResource(plural, count, count) }
        ?: stringResource(MR.string.time_ago_just_now)
}

@Composable
fun formatMessageTimestamp(timestamp: Instant): String {
    val minutes = clockValue(timestamp) { (it - timestamp).inWholeMinutes.coerceAtMost(60) }
    return when {
        minutes < 1 -> stringResource(MR.string.time_just_now)
        minutes < 60 -> stringResource(MR.string.time_minutes_ago, minutes)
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
