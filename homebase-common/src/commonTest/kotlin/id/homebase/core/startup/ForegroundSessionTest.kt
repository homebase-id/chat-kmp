package id.homebase.core.startup

import id.homebase.core.diagnostics.FrameHitchMonitor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundSessionTest {
    @Test
    fun aBackgroundWakeRunsNothingAndTheFirstForegroundRunsItOnce() = runTest {
        var report: (Boolean) -> Unit = {}
        val session = ForegroundSession(
            deferred = DeferredForegroundWork(StandardTestDispatcher(testScheduler)),
            observe = { report = it },
            newWatchdog = { null },
            newHitchMonitor = { null },
        )
        var sweeps = 0
        session.oncePerProcess("sweep") { sweeps++ }
        session.start()

        report(false); advanceTimeBy(1.seconds); runCurrent()
        assertEquals(0, sweeps)
        report(true); runCurrent()
        report(false); report(true); runCurrent()
        assertEquals(1, sweeps)
    }

    @Test
    fun leavingBeforeTheJobRanRunsItOnTheNextForeground() = runTest {
        var report: (Boolean) -> Unit = {}
        val session = ForegroundSession(
            deferred = DeferredForegroundWork(StandardTestDispatcher(testScheduler)),
            observe = { report = it },
            newWatchdog = { null },
            newHitchMonitor = { null },
        )
        var sweeps = 0
        session.oncePerProcess("sweep", delay = 5.seconds) { sweeps++ }
        session.start()

        report(true); advanceTimeBy(2.seconds); runCurrent()
        report(false); advanceTimeBy(10.seconds); runCurrent()
        assertEquals(0, sweeps)
        report(true); advanceTimeBy(6.seconds); runCurrent()
        assertEquals(1, sweeps)
    }

    @Test
    fun aRepeatedForegroundReportStartsNothingTwice() = runTest {
        var report: (Boolean) -> Unit = {}
        val session = ForegroundSession(
            deferred = DeferredForegroundWork(StandardTestDispatcher(testScheduler)),
            observe = { report = it },
            newWatchdog = { null },
            newHitchMonitor = { null },
        )
        var sweeps = 0
        session.oncePerProcess("sweep") { sweeps++ }
        session.start()

        session.onFirstScreen()
        report(true); report(true); runCurrent()

        assertEquals(1, sweeps)
    }

    @Test
    fun theHitchMonitorRunsOnlyInTheForegroundAndOnceAtATime() = runTest {
        var report: (Boolean) -> Unit = {}
        var blockedMs = 0L
        var created = 0
        val lines = mutableListOf<String>()
        val session = ForegroundSession(
            deferred = DeferredForegroundWork(StandardTestDispatcher(testScheduler)),
            observe = { report = it },
            newWatchdog = { null },
            newHitchMonitor = {
                created++
                FrameHitchMonitor(
                    enabled = MutableStateFlow(true),
                    mainDispatcher = StandardTestDispatcher(testScheduler),
                    nowMs = { testScheduler.currentTime + blockedMs },
                    log = { lines += it },
                )
            },
        )
        session.start()
        try {
            report(true); report(true); runCurrent()
            blockedMs += 120
            advanceTimeBy(10.seconds); runCurrent()
            assertEquals(1, lines.size)

            report(false); runCurrent()
            blockedMs += 120
            advanceTimeBy(20.seconds); runCurrent()
            assertEquals(1, lines.size)

            report(true); runCurrent()
            assertEquals(2, created)
        } finally {
            report(false)
        }
    }
}
