package id.homebase.api.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class UploadTimingTest {

    @Test
    fun theBodysSummaryCarriesItsTimeAndLongestPause() {
        val clock = TestTimeSource()
        val timing = UploadTiming(total = 200_000, time = clock)
        clock += 20.milliseconds
        assertNull(timing.tick(1_000))
        clock += 10.milliseconds
        assertNull(timing.tick(2_000))
        clock += 2.seconds
        assertNull(timing.tick(100_000))
        clock += 30.milliseconds
        assertEquals("body of 200000 bytes sent in 2.06s, longest pause 2s after 2000 bytes (1%)", timing.tick(200_000))

        clock += 350.milliseconds
        assertEquals("answered 350ms after the last byte", timing.answered())
    }

    @Test
    fun aWaitBeforeTheFirstByteCountsAsAPauseAtTheStart() {
        val clock = TestTimeSource()
        val timing = UploadTiming(total = 4_096, time = clock)
        clock += 3.seconds
        assertNull(timing.tick(1_024))
        clock += 5.milliseconds
        assertEquals("body of 4096 bytes sent in 3.005s, longest pause 3s after 0 bytes (0%)", timing.tick(4_096))
    }

    @Test
    fun theSummaryComesOnce() {
        val timing = UploadTiming(total = 10, time = TestTimeSource())
        timing.tick(10)
        assertNull(timing.tick(10))
    }

    @Test
    fun anUnknownLengthHasNoSummaryNorAnswer() {
        val timing = UploadTiming(total = null, time = TestTimeSource())
        assertNull(timing.tick(1_000_000))
        assertNull(timing.answered())
    }

    @Test
    fun anEmptyBodyDoesntDivideByZero() {
        assertEquals("body of 0 bytes sent in 0s, longest pause 0s after 0 bytes (0%)", UploadTiming(total = 0, time = TestTimeSource()).tick(0))
    }
}
