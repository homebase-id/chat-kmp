package id.homebase.api.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PumpGateTest {
    @Test
    fun aPumpWaitingOnTheWriterIsHaltedAtOnce() {
        val gate = PumpGate()
        var halted = 0
        gate.halt { halted++ }
        gate.halt { halted++ }
        assertEquals(1, halted)
        assertFalse(gate.enter(), "a halted pump never starts copying")
    }

    @Test
    fun aPumpInsideTheReaderIsNotHaltedUnderIt() {
        val gate = PumpGate()
        var halted = 0
        assertTrue(gate.enter())
        gate.halt { halted++ }
        assertEquals(0, halted)
        gate.leave()
        gate.halt { halted++ }
        assertEquals(1, halted)
    }

    @Test
    fun aFinishedPumpIsNotHalted() {
        val gate = PumpGate()
        var halted = 0
        gate.enter()
        gate.finish()
        gate.halt { halted++ }
        assertEquals(0, halted)
    }
}
