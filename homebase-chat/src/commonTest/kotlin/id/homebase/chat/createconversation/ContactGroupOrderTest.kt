@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.createconversation

import id.homebase.api.common.OdinId
import id.homebase.chat.selectmembers.filterAndGroup
import id.homebase.core.contacts.ContactUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class ContactGroupOrderTest {

    private val contacts = listOf("sam", "Bilbo", "Sally", "frodo", "Samwise", "Fatty", "bard")
        .map { ContactUiModel(id = Uuid.random(), odinId = OdinId("${it.lowercase()}.demo.rocks"), name = it, avatarInitials = "") }

    private val expected = mapOf(
        "B" to listOf("bard", "Bilbo"),
        "F" to listOf("Fatty", "frodo"),
        "S" to listOf("Sally", "sam", "Samwise"),
    )

    private fun List<ContactGroup>.names() = associate { group -> group.initial to group.contacts.map { it.name } }

    @Test
    fun selectMembers_sortsNamesWithinEachLetter_ignoringCase() {
        assertEquals(expected, contacts.filterAndGroup("").names())
    }

    @Test
    fun newConversation_sortsNamesWithinEachLetter_ignoringCase() {
        val groups = filterAndGroup(contacts = contacts, groupConversations = emptyList(), query = "", self = null, hasNoteToSelf = true)
            .filterIsInstance<CreateConversationListItem.Contacts>().single().contactGroups
        assertEquals(expected, groups.names())
    }

    @Test
    fun contactsWithoutName_sortByHomebaseId() {
        val unnamed = listOf("zed.demo.rocks", "amy.demo.rocks", "bob.demo.rocks")
            .map { ContactUiModel(id = Uuid.random(), odinId = OdinId(it), name = "", avatarInitials = "") }
        val group = unnamed.filterAndGroup("").single()
        assertEquals(listOf("amy.demo.rocks", "bob.demo.rocks", "zed.demo.rocks"), group.contacts.map { it.odinId.domainName })
    }
}
