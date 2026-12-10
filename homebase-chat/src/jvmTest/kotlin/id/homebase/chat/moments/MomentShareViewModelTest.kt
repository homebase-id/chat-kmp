package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.RecipientOrder
import id.homebase.chat.conversationlist.RecipientType
import id.homebase.chat.conversationlist.recipientGroups
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.testConversation
import id.homebase.core.contacts.ContactUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Share as moment from another app: the flag, the steps, the outcome; and the picker's order. */
class MomentShareViewModelTest {
    private val anna = RecipientModel.Contact(ContactUiModel(Uuid.random(), OdinId("anna.test"), "Anna", "A"))
    private val files = listOf(AttachmentInput("/a.jpg", "image/jpeg", sourceHash = Uuid.random()))

    @BeforeTest
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    private class Sent(val recipient: RecipientModel, val description: String, val attachments: List<AttachmentInput>)

    private fun kotlinx.coroutines.test.TestScope.viewModel(enabled: Boolean = true, sent: MutableList<Sent>, fail: Exception? = null) = MomentShareViewModel(
        enabled = MutableStateFlow(enabled),
        recipients = { listOf(RecipientGroupModel(RecipientType.Contacts, listOf(anna))) },
        send = { recipient, description, attachments ->
            fail?.let { throw it }
            sent += Sent(recipient, description, attachments)
        },
        scope = backgroundScope,
    )

    @Test
    fun withTheFlagOffNothingOpens() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(enabled = false, sent = mutableListOf())
        viewModel.open { files }
        assertNull(viewModel.uiState.value)
    }

    @Test
    fun aChatThenADescriptionSendsTheFilesAsOneMomentAndCloses() = runTest(UnconfinedTestDispatcher()) {
        val sent = mutableListOf<Sent>()
        var read = 0
        val viewModel = viewModel(sent = sent)

        viewModel.open { read++; files }
        assertEquals(listOf(anna), viewModel.uiState.value?.recipients?.single()?.recipients)
        viewModel.choose(anna)
        assertEquals(0, read, "nothing is downloaded before Share")
        viewModel.share("Kyoto")

        assertEquals(MomentShareEvent.Shared(anna), viewModel.events.first())
        assertEquals(anna, sent.single().recipient)
        assertEquals("Kyoto", sent.single().description)
        assertEquals(files, sent.single().attachments)
        assertNull(viewModel.uiState.value)
    }

    @Test
    fun aFailureKeepsTheSheetOpenToTryAgain() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(sent = mutableListOf(), fail = MomentSourceGone())
        viewModel.open { files }
        viewModel.choose(anna)

        viewModel.share("")

        assertEquals(MomentShareEvent.SourceGone, viewModel.events.first())
        assertEquals(anna, viewModel.uiState.value?.chosen)
        assertFalse(viewModel.uiState.value!!.sending)
    }

    @Test
    fun thePickerListsRecentChatsFirstGroupsTooThenContactsWhileForwardKeepsItsOrder() {
        fun chat(name: String, atMs: Long, group: Boolean) =
            testConversation(Uuid.random(), "me.test", if (group) listOf("a.test", "b.test") else listOf("$name.test")).copy(
                name = name, latestMessageTimestamp = Instant.fromEpochMilliseconds(atMs),
            )
        val chats = listOf(chat("trip", 3, group = true), chat("ben", 2, group = false), chat("family", 1, group = true))
        val enrich = { c: id.homebase.chat.data.ConversationUiModel -> EnrichedConversationUiModel(c, emptyList(), emptyList()) }
        val contacts = listOf(anna.contact)
        fun names(order: RecipientOrder) = recipientGroups(chats, contacts, order, enrich).associate { group ->
            group.recipientType to group.recipients.map { (it as? RecipientModel.Conversation)?.conversation?.conversation?.name ?: it.name }
        }

        assertEquals(mapOf(RecipientType.Recents to listOf("trip", "ben", "family"), RecipientType.Contacts to listOf("Anna")), names(RecipientOrder.RecentChats))
        val forward = names(RecipientOrder.Forward)
        assertEquals(listOf("ben"), forward[RecipientType.Recents])
        assertEquals(listOf("family", "trip"), forward[RecipientType.Groups])
        assertTrue(forward.keys.indexOf(RecipientType.Contacts) < forward.keys.indexOf(RecipientType.Groups))
    }
}
