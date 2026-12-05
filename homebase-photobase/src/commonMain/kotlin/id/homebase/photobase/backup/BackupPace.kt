package id.homebase.photobase.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** How many photos are hashed and prepared at once. It only slows backup: the pauses in [backupPauseReason] still hold. */
data class BackupPace(val hash: Int, val prepare: Int) {
    companion object {
        val Full = BackupPace(hash = 3, prepare = 2)
        val OnBattery = BackupPace(hash = 2, prepare = 1)
        val Gentle = BackupPace(hash = 1, prepare = 1)
    }
}

/** "Keep phone cool": slower on battery, slowest when warm, in Low Power Mode or low on battery. */
fun backupPace(settings: BackupSettings, state: DeviceState): BackupPace = when {
    !settings.keepPhoneCool -> BackupPace.Full
    state.isWarm || state.isLowPowerMode || state.isBatteryLow -> BackupPace.Gentle
    !state.isCharging -> BackupPace.OnBattery
    else -> BackupPace.Full
}

/** At most [limit] blocks at once. A lower limit lets running blocks finish and holds new ones until there's room. */
internal class PacedSlots(private val limit: StateFlow<BackupPace>, private val of: (BackupPace) -> Int) {
    private val active = MutableStateFlow(0)

    suspend fun <T> run(block: suspend () -> T): T {
        while (true) {
            val now = active.value
            if (now < of(limit.value)) {
                if (active.compareAndSet(now, now + 1)) break
            } else {
                combine(active, limit) { running, pace -> running < of(pace) }.first { it }
            }
        }
        try {
            return block()
        } finally {
            active.update { it - 1 }
        }
    }
}
