package id.homebase.api.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FirstLoadGateTest {
    private val chat = Uuid.random()
    private val contacts = Uuid.random()
    private val stickers = Uuid.random()
    private val photos = Uuid.random()

    private fun gate() = FirstLoadGate(of = chat, also = setOf(contacts, stickers))

    private fun FirstLoadGate.running(canStart: (Uuid) -> Boolean = { true }) = apply { decide(startsFresh = true, canStart) }

    @Test
    fun itIsNoFirstLoadUntilTheSessionsFirstStartFindsTheListsDriveFresh() {
        val gate = gate()
        assertEquals(FirstLoad.NotOne, gate.state.value)
        assertEquals(setOf(chat, contacts, stickers), gate.drives, "the same in any session")

        gate.decide(startsFresh = false) { true }
        assertEquals(FirstLoad.NotOne, gate.state.value)
        gate.decide(startsFresh = true) { true }
        assertEquals(FirstLoad.NotOne, gate.state.value, "said once per session: a drive read again from the start later makes none")
    }

    @Test
    fun aPartThatEndsRightAfterItWasDecidedCounts() {
        val gate = gate().running()
        assertEquals(FirstLoad.Running(awaited = setOf(chat, contacts, stickers)), gate.state.value)

        gate.ended(stickers)
        gate.ended(contacts)
        assertEquals(FirstLoad.Running(awaited = setOf(chat)), gate.state.value)
        gate.written(chat)
        assertEquals(FirstLoad.Ready(listWritten = true, written = setOf(chat)), gate.state.value)
    }

    @Test
    fun theListsDriveEndingBeforeItIsWrittenIsReadyWithoutTheList() {
        val gate = gate().running()
        gate.ended(chat)
        gate.endedAll()
        assertEquals(FirstLoad.Ready(listWritten = false), gate.state.value)
    }

    @Test
    fun aDriveWrittenStaysSoWhenItsRoundEnds() {
        val gate = gate().running()
        gate.written(chat)
        gate.ended(chat)
        assertEquals(FirstLoad.Running(awaited = setOf(contacts, stickers), written = setOf(chat)), gate.state.value)
        gate.written(photos)
        assertEquals(setOf(chat), gate.state.value.written, "only a drive it waits for")
    }

    @Test
    fun aDriveWhoseRoundCantStartIsNotWaitedFor() {
        assertEquals(FirstLoad.Running(awaited = setOf(chat)), gate().running { it == chat }.state.value)
        assertEquals(FirstLoad.Ready(listWritten = false), gate().running { false }.state.value, "nothing to wait for")
    }

    @Test
    fun onceReadyItStaysSoUntilItIsReset() {
        val gate = gate().running()
        gate.endedAll()
        val ready = gate.state.value
        assertTrue(ready is FirstLoad.Ready)

        gate.written(chat)
        gate.ended(contacts)
        gate.decide(startsFresh = true) { true }
        assertEquals(ready, gate.state.value)

        gate.reset()
        assertEquals(FirstLoad.NotOne, gate.state.value)
        assertTrue(gate.running().state.value is FirstLoad.Running, "the next session says anew")
    }

    @Test
    fun itHoldsEveryOtherDriveWhileItRunsAndNoneOtherwise() {
        val gate = gate()
        assertFalse(gate.holds(photos))

        gate.running()
        assertTrue(gate.holds(photos))
        assertFalse(gate.holds(chat) || gate.holds(contacts) || gate.holds(stickers))

        gate.endedAll()
        assertFalse(gate.holds(photos))
    }
}
