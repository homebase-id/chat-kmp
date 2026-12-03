package id.homebase.chat.services.calling

import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.ContactContent
import id.homebase.api.client.contacts.ContactName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

class CallerNameMirrorTest {
    private fun contact(odinId: String?, name: String?) = Contact(
        uniqueId = Uuid.random(), versionTag = null,
        content = ContactContent(odinId = odinId, name = name?.let { ContactName(displayName = it) }),
    )

    @Test
    fun namedContactsWithAnIdentityAreWrittenUnderTheLowercasedOdinId() = runTest {
        val written = mutableListOf<Map<String, String>>()
        mirrorCallerNames(
            flowOf(listOf(contact(" Sam.Demo.Rocks ", "Sam"), contact(null, "Phone only"), contact("x.demo.rocks", null))),
        ) { written += it }
        assertEquals(listOf(mapOf("sam.demo.rocks" to "Sam")), written)
    }
}
