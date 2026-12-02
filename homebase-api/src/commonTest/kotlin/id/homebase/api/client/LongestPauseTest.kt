package id.homebase.api.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LongestPauseTest {

    @Test
    fun theLongestGapBetweenTicksIsKeptWithWhereItStarted() {
        val clock = TestTimeSource()
        val pause = LongestPause(clock)
        clock += 20.milliseconds
        pause.tick(0)
        clock += 10.milliseconds
        pause.tick(1_000)
        clock += 2.seconds
        pause.tick(2_000)
        clock += 30.milliseconds
        pause.tick(100_000)

        assertEquals(2.seconds, pause.longest)
        assertEquals(2_000, pause.after)
        assertEquals("longest pause 2s after 2000 bytes (1%)", pause.describe(200_000))
    }

    @Test
    fun aWaitBeforeTheFirstTickCountsFromTheStart() {
        val clock = TestTimeSource()
        val pause = LongestPause(clock)
        clock += 3.seconds
        pause.tick(0)
        clock += 5.milliseconds
        pause.tick(4_096)

        assertEquals(3.seconds, pause.longest)
        assertEquals(0, pause.after)
    }

    @Test
    fun anUnknownLengthStillDescribes() {
        assertEquals("longest pause 0s after 0 bytes (0%)", LongestPause(TestTimeSource()).describe(0))
    }
}
