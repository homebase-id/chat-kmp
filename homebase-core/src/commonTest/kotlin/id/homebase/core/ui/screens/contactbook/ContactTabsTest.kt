package id.homebase.core.ui.screens.contactbook

import kotlin.test.Test
import kotlin.test.assertEquals

class ContactTabsTest {
    @Test
    fun callsSitsSecondAndOnlyWhenCallingIsAvailable() {
        assertEquals(
            listOf(ContactTab.KNOWN, ContactTab.CALLS, ContactTab.NEW, ContactTab.CIRCLES),
            contactTabs(callsAvailable = true),
        )
        assertEquals(
            listOf(ContactTab.KNOWN, ContactTab.NEW, ContactTab.CIRCLES),
            contactTabs(callsAvailable = false),
        )
    }

    @Test
    fun contactsIsStillTheDefaultTab() {
        assertEquals(ContactTab.KNOWN, ContactBookUiState().selectedTab)
    }
}
