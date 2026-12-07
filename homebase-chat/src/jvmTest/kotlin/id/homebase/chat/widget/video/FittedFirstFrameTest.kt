package id.homebase.chat.widget.video

import kotlin.test.Test
import kotlin.test.assertEquals

class FittedFirstFrameTest {
    private var reports = 0
    private val gate = FittedFirstFrame { reports++ }

    @Test
    fun reportsOnceBothHaveHappenedInEitherOrder() {
        gate.rendered()
        assertEquals(0, reports, "rendered but stretched")
        gate.fitted()
        assertEquals(1, reports)
        gate.fitted()
        gate.rendered()
        assertEquals(1, reports, "once")

        val other = FittedFirstFrame { reports++ }
        other.fitted()
        other.rendered()
        assertEquals(2, reports)
    }

    @Test
    fun aNewSizeNeedsAFreshFitAndAClosedGateStaysQuiet() {
        gate.fitted()
        gate.resized()
        gate.rendered()
        assertEquals(0, reports, "fitted to the last video's size")
        gate.close()
        gate.fitted()
        assertEquals(0, reports, "closed with its surface")
    }
}
