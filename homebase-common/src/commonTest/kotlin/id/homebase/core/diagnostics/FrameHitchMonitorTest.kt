package id.homebase.core.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class FrameHitchMonitorTest {
    @Test
    fun lateTicksBelowTheHitchAreNotCounted() {
        val tally = HitchTally(hitchMs = 50)
        tally.record(0)
        tally.record(49)
        assertNull(tally.line())
    }

    @Test
    fun aWindowReportsCountWorstAndTotal() {
        val tally = HitchTally(hitchMs = 50)
        tally.record(60)
        tally.record(200)
        assertEquals("hitches=2 worst=200ms total=260ms", tally.line())
    }

    @Test
    fun aBlockedMainThreadIsLoggedAtTheEndOfItsWindow() = runTest {
        var blockedMs = 0L
        val lines = mutableListOf<String>()
        val monitor = FrameHitchMonitor(
            enabled = MutableStateFlow(true),
            mainDispatcher = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime + blockedMs },
            log = { lines += it },
        )
        try {
            monitor.start()
            runCurrent()

            advanceTimeBy(1_000)
            blockedMs += 120
            advanceTimeBy(1_000)
            assertEquals(emptyList(), lines)

            advanceTimeBy(8_100)
            assertEquals(listOf("hitches=1 worst=120ms total=120ms"), lines)

            advanceTimeBy(10_100)
            assertEquals(1, lines.size)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun itMeasuresOnlyWhileTurnedOn() = runTest {
        val enabled = MutableStateFlow(false)
        var blockedMs = 0L
        val lines = mutableListOf<String>()
        val monitor = FrameHitchMonitor(
            enabled = enabled,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime + blockedMs },
            log = { lines += it },
        )
        try {
            monitor.start()
            runCurrent()
            blockedMs += 120
            advanceTimeBy(10_100)
            assertEquals(emptyList(), lines)

            enabled.value = true
            runCurrent()
            advanceTimeBy(1_000)
            blockedMs += 120
            advanceTimeBy(9_100)
            assertEquals(1, lines.size)

            enabled.value = false
            runCurrent()
            blockedMs += 120
            advanceTimeBy(10_100)
            assertEquals(1, lines.size)

            enabled.value = true
            runCurrent()
            advanceTimeBy(1_000)
            blockedMs += 90
            advanceTimeBy(1_000)
            enabled.value = false
            runCurrent()
            assertEquals("hitches=1 worst=90ms total=90ms", lines.last())
        } finally {
            monitor.stop()
        }
    }
}
