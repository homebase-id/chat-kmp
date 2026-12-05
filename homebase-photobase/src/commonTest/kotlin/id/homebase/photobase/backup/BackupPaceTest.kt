package id.homebase.photobase.backup

import kotlinx.coroutines.CompletableDeferred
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
    fun aLowerPaceHoldsNewWorkUntilRunningWorkEnds() = runTest {
        val pace = MutableStateFlow(BackupPace.Full)
        val slots = PacedSlots(pace) { it.prepare }
        val release = List(3) { CompletableDeferred<Unit>() }
        var running = 0
        val jobs = release.map { gate -> launch { slots.run { running++; gate.await(); running-- } } }
        runCurrent()
        assertEquals(2, running)

        pace.value = BackupPace.Gentle
        release[0].complete(Unit)
        runCurrent()
        assertEquals(1, running)
        release[1].complete(Unit)
        runCurrent()
        assertEquals(1, running)

        release[2].complete(Unit)
        jobs.forEach { it.join() }
        assertEquals(0, running)
    }
}
