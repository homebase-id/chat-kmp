package id.homebase.photobase.backup

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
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
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isCharging = false, isLowPowerMode = true)))
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isCharging = false, isBatteryLow = true)))
    }

    @Test
    fun chargingLiftsLowPowerAndLowBatteryButNotWarmth() {
        val on = BackupSettings(keepPhoneCool = true)
        assertEquals(BackupPace.Full, backupPace(on, cool.copy(isLowPowerMode = true, isBatteryLow = true)))
        assertEquals(BackupPace.Gentle, backupPace(on, cool.copy(isWarm = true)))
    }

    @Test
    fun aLowerPaceHoldsTheWorkersAboveItBeforeTheyTakeAnItem() = runTest {
        val pace = MutableStateFlow(BackupPace.Gentle)
        val paced = PacedChannel(Channel<Int>(), pace) { it.prepare }
        val taken = mutableListOf<Pair<Int, Int>>()
        val workers = List(BackupPace.Full.prepare) { worker ->
            launch { while (true) taken += worker to (paced.receive(worker) ?: break) }
        }
        paced.channel.send(1)
        paced.channel.send(2)
        runCurrent()
        assertEquals(listOf(0 to 1, 0 to 2), taken)

        pace.value = BackupPace.Full
        runCurrent()
        paced.channel.send(3)
        paced.channel.send(4)
        runCurrent()
        assertEquals(setOf(0, 1), taken.drop(2).map { it.first }.toSet())
        paced.channel.close()
        workers.forEach { it.join() }
    }

    @Test
    fun closingTheChannelReleasesTheWorkersThePaceHolds() = runTest {
        val paced = PacedChannel(Channel<Int>(), MutableStateFlow(BackupPace.Gentle)) { it.hash }
        val workers = List(BackupPace.Full.hash) { worker -> launch { while (paced.receive(worker) != null) Unit } }
        paced.channel.send(1)
        paced.channel.close()
        workers.forEach { it.join() }
    }

    @Test
    fun aWorkerBusyWithExemptWorkLetsTheNextOneTakeItsTurn() = runTest {
        val videos = MutableStateFlow(0)
        val paced = PacedChannel(Channel<Int>(), MutableStateFlow(BackupPace.Gentle), videos) { it.prepare }
        val taken = mutableListOf<Int>()
        val second = launch { taken += paced.receive(1) ?: return@launch }
        runCurrent()
        videos.value = 1
        runCurrent()
        paced.channel.send(7)
        runCurrent()
        assertEquals(listOf(7), taken)
        second.join()
    }
}
