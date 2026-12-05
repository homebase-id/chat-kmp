package id.homebase.core.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
