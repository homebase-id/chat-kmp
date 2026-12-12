package id.homebase.core.ui.screens.nudge

import id.homebase.api.storage.SharedPreferences
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * How long a [FloatingNudgeCard] stays away after "Not now", per nudge [name] and identity: [snoozeFor] each time,
 * and for good after [maxDismissals], when only its line in Settings is left.
 */
class NudgeSnooze(
    private val name: String,
    private val clock: Clock = Clock.System,
    private val snoozeFor: Duration = 30.days,
    private val maxDismissals: Int = 3,
) {
    fun isSnoozed(identity: String): Boolean =
        SharedPreferences.getInt(dismissalsKey(identity)) >= maxDismissals ||
            clock.now().toEpochMilliseconds() < SharedPreferences.getLong(untilKey(identity))

    fun dismiss(identity: String) {
        SharedPreferences.putInt(dismissalsKey(identity), SharedPreferences.getInt(dismissalsKey(identity)) + 1)
        SharedPreferences.putLong(untilKey(identity), (clock.now() + snoozeFor).toEpochMilliseconds())
    }

    fun reset(identity: String) {
        SharedPreferences.remove(dismissalsKey(identity))
        SharedPreferences.remove(untilKey(identity))
    }

    private fun dismissalsKey(identity: String) = "nudge_${name}_${identity}_dismissals"
    private fun untilKey(identity: String) = "nudge_${name}_${identity}_snoozed_until_ms"
}
