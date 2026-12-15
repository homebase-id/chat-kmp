package id.homebase.core.contactbook

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContactAppDataSlotsTest {
    private val contacts = """{"iCanLocate":true,"savedAt":200}"""
    private val chat = """{"iCanLocate":false,"savedAt":100}"""
    private val beforeStamps = """{"iCanLocate":false}"""

    @Test
    fun theLaterSaveWinsWhicheverSlotItIsIn() {
        assertEquals(contacts, ContactAppDataSlots.newest(listOf(contacts, chat)))
        assertEquals(contacts, ContactAppDataSlots.newest(listOf(chat, contacts)))
    }

    @Test
    fun aSaveFromBeforeStampsLosesToAnyStampedOne() {
        assertEquals(contacts, ContactAppDataSlots.newest(listOf(contacts, beforeStamps)))
        assertEquals(beforeStamps, ContactAppDataSlots.newest(listOf(null, beforeStamps)))
        assertNull(ContactAppDataSlots.newest(listOf(null, null)))
    }

    @Test
    fun onATieTheFirstSlotWins() {
        assertEquals(beforeStamps, ContactAppDataSlots.newest(listOf(beforeStamps, """{"iCanLocate":true}""")))
    }

    @Test
    fun aClearedSaveStillHidesAnOlderSlot() {
        val cleared = ContactAppDataSlots.stamped("{}", emptyList(), now = 300)
        assertEquals("""{"savedAt":300}""", cleared)
        assertEquals(cleared, ContactAppDataSlots.newest(listOf(cleared, contacts)))
    }

    @Test
    fun stampingKeepsTheFields() {
        assertEquals("""{"iCanLocate":true,"savedAt":5}""", ContactAppDataSlots.stamped("""{"iCanLocate":true,"savedAt":1}""", emptyList(), now = 5))
    }

    @Test
    fun aSaveFromASlowClockStillBeatsWhatItRead() {
        val saved = ContactAppDataSlots.stamped("""{"iCanLocate":false}""", listOf(contacts, chat, beforeStamps), now = 150)
        assertEquals("""{"iCanLocate":false,"savedAt":201}""", saved)
        assertEquals(saved, ContactAppDataSlots.newest(listOf(contacts, saved)))
    }
}
