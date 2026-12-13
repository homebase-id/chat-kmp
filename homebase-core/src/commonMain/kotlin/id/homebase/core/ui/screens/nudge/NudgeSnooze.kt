package id.homebase.core.ui.screens.nudge

import id.homebase.api.storage.SharedPreferences
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val REMIND_IN = 7.days

/** A [FloatingNudgeCard]'s "remind me later" and "don't show again", per nudge and identity. */
class NudgeSnooze(private val name: String, private val clock: Clock = Clock.System) {
    fun isSnoozed(identity: String): Boolean =
        SharedPreferences.getBoolean(neverKey(identity)) ||
            clock.now().toEpochMilliseconds() < SharedPreferences.getLong(untilKey(identity))

    fun remindLater(identity: String) {
        SharedPreferences.putLong(untilKey(identity), (clock.now() + REMIND_IN).toEpochMilliseconds())
    }

    fun never(identity: String) {
        SharedPreferences.putBoolean(neverKey(identity), true)
    }

    private fun neverKey(identity: String) = "nudge_${name}_${identity}_never"
    private fun untilKey(identity: String) = "nudge_${name}_${identity}_snoozed_until_ms"
}
