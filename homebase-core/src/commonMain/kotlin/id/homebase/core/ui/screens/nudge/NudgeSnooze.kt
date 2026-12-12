package id.homebase.core.ui.screens.nudge

import id.homebase.api.storage.SharedPreferences
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val SNOOZE_FOR = 30.days
private const val MAX_DISMISSALS = 3

/** "Not now" on a [FloatingNudgeCard], per nudge and identity; the last one is for good, leaving its line in Settings. */
class NudgeSnooze(private val name: String, private val clock: Clock = Clock.System) {
    fun isSnoozed(identity: String): Boolean =
        SharedPreferences.getInt(dismissalsKey(identity)) >= MAX_DISMISSALS ||
            clock.now().toEpochMilliseconds() < SharedPreferences.getLong(untilKey(identity))

    fun dismiss(identity: String) {
        SharedPreferences.putInt(dismissalsKey(identity), SharedPreferences.getInt(dismissalsKey(identity)) + 1)
        SharedPreferences.putLong(untilKey(identity), (clock.now() + SNOOZE_FOR).toEpochMilliseconds())
    }

    private fun dismissalsKey(identity: String) = "nudge_${name}_${identity}_dismissals"
    private fun untilKey(identity: String) = "nudge_${name}_${identity}_snoozed_until_ms"
}
