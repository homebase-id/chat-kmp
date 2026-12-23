package id.homebase.chat.groodle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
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

/** "HH:MM" in 24h, from a LocalDateTime. */
fun formatHourMinute(local: LocalDateTime): String {
    val h = local.hour.toString().padStart(2, '0')
    val m = local.minute.toString().padStart(2, '0')
    return "$h:$m"
}
