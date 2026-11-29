package id.homebase.core.startup

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DeferredForegroundWorkTest {
    @Test
    fun jobsWaitTheirDelayAndRunOneAtATimeInDueOrder() = runTest {
        val work = DeferredForegroundWork(StandardTestDispatcher(testScheduler))
        val log = mutableListOf<String>()
        work.after(10.seconds, "later") { log += "later" }
        work.after(5.seconds, "sooner") {
            log += "sooner start"
            delay(8.seconds)
            log += "sooner end"
        }

        advanceTimeBy(4.seconds); runCurrent()
        assertEquals(emptyList(), log)
        advanceTimeBy(6.seconds); runCurrent()
        assertEquals(listOf("sooner start"), log)
        advanceTimeBy(8.seconds); runCurrent()
        assertEquals(listOf("sooner start", "sooner end", "later"), log)
    }

    @Test
    fun leavingTheForegroundDropsWhatHasNotRun() = runTest {
        val work = DeferredForegroundWork(StandardTestDispatcher(testScheduler))
        var ran = false
        work.after(5.seconds, "sweep") { ran = true }

        work.dropPending()
        advanceTimeBy(10.seconds); runCurrent()

        assertFalse(ran)
    }

    @Test
    fun aFailingJobDoesNotStopTheNext() = runTest {
        val work = DeferredForegroundWork(StandardTestDispatcher(testScheduler))
        var ran = false
        work.after(1.seconds, "broken") { error("boom") }
        work.after(2.seconds, "next") { ran = true }

        advanceTimeBy(3.seconds); runCurrent()

        assertTrue(ran)
    }
}
