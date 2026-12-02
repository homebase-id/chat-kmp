package id.homebase.api.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class UploadTimingTest {

    @Test
    fun theBodysSummaryCarriesItsTimesAndLongestPause() {
        val clock = TestTimeSource()
        val timing = UploadTiming(total = 200_000, time = clock)
        clock += 20.milliseconds
        assertNull(timing.tick(1_000))
        clock += 10.milliseconds
        assertNull(timing.tick(2_000))
        clock += 2.seconds
        assertNull(timing.tick(100_000))
        clock += 30.milliseconds
        assertEquals(
            "first byte after 20ms, body of 200000 bytes written in 2.04s, longest pause 2s after 2000 bytes (1%)",
            timing.tick(200_000),
        )

        clock += 350.milliseconds
        assertEquals(350.milliseconds, timing.sinceBody())
    }

    @Test
    fun aSlowConnectIsTheFirstByteNotAPause() {
        val clock = TestTimeSource()
        val timing = UploadTiming(total = 4_096, time = clock)
        clock += 3.seconds
        assertNull(timing.tick(1_024))
        clock += 5.milliseconds
        assertEquals(
            "first byte after 3s, body of 4096 bytes written in 5ms, longest pause 5ms after 1024 bytes (25%)",
            timing.tick(4_096),
        )
    }

    @Test
    fun theSummaryComesOnce() {
        val timing = UploadTiming(total = 10, time = TestTimeSource())
        timing.tick(10)
        assertNull(timing.tick(10))
    }

    @Test
    fun beforeTheBodyEndsThereIsNoWaitAfterIt() {
        val timing = UploadTiming(total = 10, time = TestTimeSource())
        timing.tick(5)
        assertNull(timing.sinceBody())
    }

    @Test
    fun aResentBodyGetsItsOwnTimeline() {
        val clock = TestTimeSource()
        val timing = UploadTiming(total = 100, time = clock)
        timing.tick(100)
        clock += 4.seconds
        assertEquals("body restarted after 100 bytes", timing.tick(40))
        assertNull(timing.sinceBody())
        assertEquals(40, timing.sent)
        clock += 1.seconds
        assertEquals("first byte after 4s, body of 100 bytes written in 1s, longest pause 1s after 40 bytes (40%)", timing.tick(100))
    }

    @Test
    fun theStallWatchdogReadsTheBytesSent() {
        val timing = UploadTiming(total = 100, time = TestTimeSource())
        timing.tick(30)
        assertEquals(30, timing.sent)
    }

    @Test
    fun anUnknownLengthHasNoSummaryNorWait() {
        val timing = UploadTiming(total = null, time = TestTimeSource())
        assertNull(timing.tick(1_000_000))
        assertNull(timing.sinceBody())
    }

    @Test
    fun anEmptyBodyDoesntDivideByZero() {
        assertEquals(
            "first byte after 0s, body of 0 bytes written in 0s, longest pause 0s after 0 bytes (0%)",
            UploadTiming(total = 0, time = TestTimeSource()).tick(0),
        )
    }
}
