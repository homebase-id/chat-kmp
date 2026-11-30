@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services.calling

import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.ContactContent
import id.homebase.api.client.contacts.ContactName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class CallerNameMapBuilderTest {

    private fun contact(odinId: String?, displayName: String? = null): Contact = Contact(
        uniqueId = Uuid.random(),
        versionTag = null,
        content = ContactContent(
            odinId = odinId,
            name = displayName?.let { ContactName(displayName = it) },
        ),
    )

    @Test
    fun mapsOdinIdToDisplayName() {
        val contacts = listOf(
            contact("frodo.baggins.demo.rocks", "Frodo Baggins"),
            contact("sam.dotyou.cloud", "Samwise Gamgee"),
        )
        val map = buildCallerNameMap(contacts)
        assertEquals("Frodo Baggins", map["frodo.baggins.demo.rocks"])
        assertEquals("Samwise Gamgee", map["sam.dotyou.cloud"])
        assertEquals(2, map.size)
    }

    @Test
    fun skipsContactWithoutOdinId() {
        assertTrue(buildCallerNameMap(listOf(contact(null, "No Id"))).isEmpty())
    }

    @Test
    fun skipsContactWhereNameEqualsOdinId() {
        assertTrue(buildCallerNameMap(listOf(contact("frodo.demo.rocks", "frodo.demo.rocks"))).isEmpty())
    }

    @Test
    fun skipsContactWithoutDisplayName() {
        assertTrue(buildCallerNameMap(listOf(contact("frodo.demo.rocks", null))).isEmpty())
    }
}
