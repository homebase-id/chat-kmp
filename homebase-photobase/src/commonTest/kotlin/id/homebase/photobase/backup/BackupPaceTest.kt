package id.homebase.photobase.backup

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class BackupPaceTest {
    private val cool = DeviceState(hasNetwork = true, isUnmetered = true, isCharging = true, isBatteryLow = false, isLowPowerMode = false)

    @Test
    fun offRunsFullSpeedWhateverThePhone() {
        val off = BackupSettings(keepPhoneCool = false)
        assertEquals(BackupPace.Full, backupPace(off, cool.copy(isCharging = false, isWarm = true, isLowPowerMode = true)))
    }

    @Test
    fun onSlowsOnBatteryAndMoreWhenWarmOrSaving() {
        val on = BackupSettings(keepPhoneCool = true)
        assertEquals(BackupPace.Full, backupPace(on, cool))
        assertEquals(BackupPace.OnBattery, backupPace(on, cool.copy(isCharging = false)))
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isWarm = true)))
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isLowPowerMode = true)))
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isCharging = false, isBatteryLow = true)))
    }

    @Test
    fun aLowerPaceHoldsTheWorkersAboveItUntilItRisesAgain() = runTest {
        val pace = MutableStateFlow(BackupPace.Gentle)
        val turns = mutableListOf<Int>()
        val workers = List(BackupPace.Full.prepare) { worker ->
            launch {
                pace.awaitTurn(worker) { it.prepare }
                turns += worker
            }
        }
        runCurrent()
        assertEquals(listOf(0), turns)

        pace.value = BackupPace.Full
        workers.forEach { it.join() }
        assertEquals(listOf(0, 1), turns)
    }
}
