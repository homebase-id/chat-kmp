package id.homebase.chat.groodle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** A slot's start in the device zone, plus the organizer's wall clock when their zone differs. */
data class GroodleSlotTimes(
    val viewerStartLocal: LocalDateTime,
    val authoredStartLocal: LocalDateTime?,
    val authoredTzId: String?,
)

/** Pure variant — testable. */
fun computeSlotTimes(slot: GroodleSlot, authoredZoneId: String, viewerTz: TimeZone): GroodleSlotTimes {
    val authoredTz = runCatching { TimeZone.of(authoredZoneId) }.getOrElse { viewerTz }
    val viewerStart = Instant.fromEpochMilliseconds(slot.startUtcMs).toLocalDateTime(viewerTz)
    val zonesDiffer = authoredTz.id != viewerTz.id
    val authoredStart = if (zonesDiffer) {
        Instant.fromEpochMilliseconds(slot.startUtcMs).toLocalDateTime(authoredTz)
    } else null
    return GroodleSlotTimes(
        viewerStartLocal = viewerStart,
        authoredStartLocal = authoredStart,
        authoredTzId = if (zonesDiffer) authoredTz.id else null,
    )
}

@Composable
fun rememberSlotTimes(slot: GroodleSlot, authoredZoneId: String): GroodleSlotTimes =
    remember(slot.startUtcMs, slot.endUtcMs, authoredZoneId) {
        computeSlotTimes(slot, authoredZoneId, TimeZone.currentSystemDefault())
    }

fun draftSlotStart(date: LocalDate, time: LocalTime, tz: TimeZone): Instant =
    LocalDateTime(date, time).toInstant(tz)

/** The date picker hands each day over as its UTC midnight. */
fun isSelectableSlotDay(utcMidnightMs: Long, today: LocalDate): Boolean =
    utcMidnightMs >= today.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

/** 09:00, or on a day where that has passed, the next whole hour (23:59 when none is left). */
fun defaultSlotTime(date: LocalDate, now: Instant, tz: TimeZone): LocalTime {
    val nineAm = LocalTime(9, 0)
    if (draftSlotStart(date, nineAm, tz) > now) return nineAm
    val hour = now.toLocalDateTime(tz).hour + 1
    return if (hour < 24) LocalTime(hour, 0) else LocalTime(23, 59)
}
