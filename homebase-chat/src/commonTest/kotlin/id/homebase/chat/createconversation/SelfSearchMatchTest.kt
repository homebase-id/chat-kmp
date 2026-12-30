@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.createconversation

import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.conversation
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.convo.ConversationsData
import id.homebase.core.contacts.ContactUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The self-search seam behind "searching your own name surfaces Note to Self as a 'Name (you)' row
 * with your avatar" (#895). Covers the matcher/label helpers and [filterAndGroup]'s list shaping:
 * self row only on a match, your own identity excluded from the normal contact rows.
 */
class SelfSearchMatchTest {

    private fun session(displayName: String?, handle: String = "samwise.gamgee.demo.rocks") =
        OwnerSession(
            odinId = OdinId(handle),
            displayName = displayName,
            firstName = null,
            surName = null,
            profileImageFileId = null,
            profileImageFileKey = null,
            profileImagePreviewThumbnail = null,
            status = null,
        )

    private fun contact(name: String, handle: String) =
        ContactUiModel(id = Uuid.random(), odinId = OdinId(handle), name = name, avatarInitials = "")

    // ---- matchesQuery / displayLabel ----

    @Test
    fun matches_displayName_caseInsensitive() {
        assertTrue(session("Samwise Gamgee").matchesQuery("sam"))
        assertTrue(session("Samwise Gamgee").matchesQuery("GAMGEE"))
    }

    @Test
    fun matches_handle_evenWhenNameDoesnt() {
        // A different display name, but the query hits the odinId handle.
        assertTrue(session("Frodo Baggins").matchesQuery("gamgee.demo"))
    }

    @Test
    fun noMatch_whenQueryHitsNeither() {
        assertFalse(session("Frodo Baggins").matchesQuery("mordor"))
    }

    @Test
    fun nullSession_neverMatches() {
        assertFalse((null as OwnerSession?).matchesQuery("sam"))
    }

    @Test
    fun blankQuery_neverMatches() {
        assertFalse(session("Samwise Gamgee").matchesQuery("   "))
    }

    @Test
    fun displayLabel_prefersName() {
        assertEquals("Samwise Gamgee", session("Samwise Gamgee").displayLabel())
    }

    @Test
    fun displayLabel_fallsBackToHandle_whenNameNullOrBlank() {
        val expected = OdinId("samwise.gamgee.demo.rocks").domainName
        assertEquals(expected, session(displayName = null).displayLabel())
        assertEquals(expected, session(displayName = "   ").displayLabel())
    }

    // ---- filterAndGroup (the feature seam) ----

    private fun itemsFor(
        query: String,
        hasNoteToSelf: Boolean = true,
        self: OwnerSession? = session("Samwise Gamgee"),
        contacts: List<ContactUiModel> = emptyList(),
    ) = filterAndGroup(contacts = contacts, groupConversations = emptyList(), query = query, self = self, hasNoteToSelf = hasNoteToSelf)

    @Test
    fun filterAndGroup_idle_showsStandingActions_andNoSelfRow() {
        val items = itemsFor("", contacts = listOf(contact("Frodo Baggins", "frodo.baggins.demo.rocks")))
        val note = items.filterIsInstance<CreateConversationListItem.NoteToSelf>().single()
        assertNull(note.self) // idle Note to Self carries no self ref → plain "Note to Self"
        assertTrue(items.any { it is CreateConversationListItem.NewGroup })
        assertTrue(items.any { it is CreateConversationListItem.NewContact })
    }

    @Test
    fun filterAndGroup_selfMatch_emitsSelfRowWithAvatarData() {
        val self = session("Samwise Gamgee")
        val items = itemsFor("sam", self = self)

        val ref = assertNotNull(
            items.filterIsInstance<CreateConversationListItem.NoteToSelf>().single().self
        )
        assertEquals(self.odinId, ref.odinId)
        assertEquals("Samwise Gamgee", ref.name)
        assertEquals("SG", ref.initials) // OwnerSession.initials() from the display name
    }

    @Test
    fun filterAndGroup_withoutTheConversation_listsNoNoteToSelf() {
        val idle = itemsFor("", hasNoteToSelf = false)
        assertEquals(listOf(CreateConversationListItem.NewContact, CreateConversationListItem.NewGroup), idle.take(2))
        assertTrue((idle + itemsFor("sam", hasNoteToSelf = false)).none { it is CreateConversationListItem.NoteToSelf })
    }

    @Test
    fun opensNoteToSelf_onlyFromAReadyListThatHasIt() {
        val self = conversation(id = ChatProtocol.ConversationWithYourselfId)
        fun readyWith(row: ConversationUiModel) = ConversationsData(dataReady = true, items = listOf(row))
        assertTrue(readyWith(self).opensNoteToSelf())
        assertFalse(readyWith(self).copy(dataReady = false).opensNoteToSelf())
        assertFalse(readyWith(conversation()).opensNoteToSelf())
        assertTrue(readyWith(self.copy(conversationState = ConversationState.Archived)).opensNoteToSelf())
        assertFalse(readyWith(self.copy(conversationState = ConversationState.Deleted)).opensNoteToSelf(), "a deleted one")
    }

    @Test
    fun filterAndGroup_excludesSelfFromContactRows_keepsDifferentSameName() {
        val items = itemsFor(
            "sam",
            self = session("Samwise Gamgee", handle = "samwise.gamgee.demo.rocks"),
            contacts = listOf(
                contact("Samwise Gamgee", "samwise.gamgee.demo.rocks"), // self, as a stored contact
                contact("Samwise Gamgee", "samwisegamgee.me"),          // a DIFFERENT Samwise
            ),
        )
        val rows = items.filterIsInstance<CreateConversationListItem.Contacts>()
            .single().contactGroups.flatMap { it.contacts }.map { it.odinId.toString() }

        assertTrue("samwisegamgee.me" in rows)             // the other person stays
        assertFalse("samwise.gamgee.demo.rocks" in rows)   // your own identity is filtered out
    }

    @Test
    fun filterAndGroup_noSelfMatch_emitsNoSelfRow() {
        assertTrue(itemsFor("mordor").filterIsInstance<CreateConversationListItem.NoteToSelf>().isEmpty())
    }
}
