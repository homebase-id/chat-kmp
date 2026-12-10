package id.homebase.chat.moments

import id.homebase.api.HomebaseProtocol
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CancellationException
import id.homebase.api.client.FailureKind
import id.homebase.api.file.SourceUnavailableException
import id.homebase.chat.conversationlist.sendable
import id.homebase.chat.data.ConversationState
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

    private fun kotlinx.coroutines.test.TestScope.viewModel(
        enabled: Boolean = true,
        sent: MutableList<Sent>,
        fail: Exception? = null,
        recipients: List<RecipientGroupModel>? = listOf(RecipientGroupModel(RecipientType.Contacts, listOf(anna))),
    ) = MomentShareViewModel(
        enabled = MutableStateFlow(enabled),
        recipients = flowOf(recipients),
        send = { recipient, description, attachments ->
            fail?.let { throw it }
            sent += Sent(recipient, description, attachments)
        },
        scope = backgroundScope,
    )

    @Test
    fun withTheFlagOffNothingOpens() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(enabled = false, sent = mutableListOf())
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        assertNull(viewModel.uiState.value)
    }

    @Test
    fun aChatThenADescriptionSendsTheFilesAsOneMomentAndCloses() = runTest(UnconfinedTestDispatcher()) {
        val sent = mutableListOf<Sent>()
        var read = 0
        val viewModel = viewModel(sent = sent)

        viewModel.open(MomentPicks(listOf("image/jpeg")) { read++; files })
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
    fun aFailureIsShownInTheSheetWhichStaysOpenToTryAgain() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(sent = mutableListOf(), fail = MomentSourceGone())
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        viewModel.choose(anna)

        viewModel.share("")

        val state = viewModel.uiState.value!!
        assertEquals(MomentShareEvent.SourceGone, state.failure)
        assertEquals(anna, state.chosen)
        assertFalse(state.sending)
        viewModel.choose(null)
        assertNull(viewModel.uiState.value!!.failure)
    }

    @Test
    fun aFailureNamesItsKindAndNeverTheExceptionsOwnText() = runTest(UnconfinedTestDispatcher()) {
        fun failureOf(e: Exception): MomentShareEvent? {
            val viewModel = viewModel(sent = mutableListOf(), fail = e)
            viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
            viewModel.choose(anna)
            viewModel.share("")
            return viewModel.uiState.value!!.failure
        }

        assertEquals(MomentShareEvent.Failed(FailureKind.Other, null), failureOf(IllegalArgumentException("Failed requirement: payload key")))
        assertEquals(MomentShareEvent.SourceGone, failureOf(SourceUnavailableException("/gone.jpg")))
        assertEquals(MomentShareEvent.VideoNotConverted, failureOf(MomentVideoNotConverted()))
    }

    @Test
    fun aCancellationUnderTheSendIsAFailureNotASilentStop() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(sent = mutableListOf(), fail = CancellationException("a callee's job was cancelled"))
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        viewModel.choose(anna)

        viewModel.share("")

        assertEquals(MomentShareEvent.Failed(FailureKind.Other, null), viewModel.uiState.value!!.failure)
        assertFalse(viewModel.uiState.value!!.sending)
    }

    @Test
    fun thePickerFollowsTheListAsItArrives() = runTest(UnconfinedTestDispatcher()) {
        val listed = MutableStateFlow<List<RecipientGroupModel>?>(emptyList())
        val viewModel = MomentShareViewModel(MutableStateFlow(true), listed, { _, _, _ -> }, backgroundScope)
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        assertEquals(emptyList(), viewModel.uiState.value!!.recipients)

        listed.value = listOf(RecipientGroupModel(RecipientType.Contacts, listOf(anna)))

        assertEquals(listOf(anna), viewModel.uiState.value!!.recipients!!.single().recipients)
    }

    @Test
    fun chatsTheUserLeftOrWasRemovedFromArentOffered() {
        fun chat(state: ConversationState, atMs: Long) =
            testConversation(Uuid.random(), "me.test", listOf("a.test")).copy(conversationState = state, latestMessageTimestamp = Instant.fromEpochMilliseconds(atMs))
        val chats = ConversationState.entries.mapIndexed { i, state -> chat(state, i.toLong()) }

        assertEquals(listOf(ConversationState.Archived, ConversationState.Active), chats.sendable().map { it.conversationState })
    }

    @Test
    fun aPickThatIsntAPhotoOrVideoStopsBeforeAnythingIsReadAndSaysHowMany() = runTest(UnconfinedTestDispatcher()) {
        var read = 0
        val viewModel = viewModel(sent = mutableListOf())

        viewModel.open(MomentPicks(listOf("image/jpeg", "application/pdf", "audio/mp4")) { read++; files })

        assertEquals(MomentShareEvent.NotPhotoOrVideo(2), viewModel.events.first())
        assertNull(viewModel.uiState.value)
        assertEquals(0, read)
    }

    @Test
    fun moreThanAMomentHoldsStopsBeforeAnythingIsReadCountingAVideoTwice() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(sent = mutableListOf())

        viewModel.open(MomentPicks(List(13) { "video/mp4" }) { files })
        assertEquals(MomentShareEvent.TooMany(HomebaseProtocol.MaxPayloadsPerFile), viewModel.events.first())
        viewModel.open(MomentPicks(List(26) { "image/jpeg" }) { files })
        assertEquals(MomentShareEvent.TooMany(HomebaseProtocol.MaxPayloadsPerFile), viewModel.events.first())
        assertNull(viewModel.uiState.value)

        viewModel.open(MomentPicks(List(12) { "video/mp4" } + "image/jpeg") { files })
        assertTrue(viewModel.uiState.value != null)
    }

    @Test
    fun withoutASessionTheSheetAsksForASignIn() = runTest(UnconfinedTestDispatcher()) {
        val viewModel = viewModel(sent = mutableListOf(), recipients = null)
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        assertTrue(viewModel.uiState.value!!.signedOut)
    }

    @Test
    fun anOutcomeAfterTheSheetIsGoneGoesToTheAppsSnackbar() = runTest(UnconfinedTestDispatcher()) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val viewModel = MomentShareViewModel(
            enabled = MutableStateFlow(true),
            recipients = flowOf(listOf(RecipientGroupModel(RecipientType.Contacts, listOf(anna)))),
            send = { _, _, _ -> gate.await(); throw MomentSourceGone() },
            scope = backgroundScope,
        )
        val store = androidx.lifecycle.ViewModelStore().apply { put("share", viewModel) }
        viewModel.open(MomentPicks(listOf("image/jpeg")) { files })
        viewModel.choose(anna)
        viewModel.share("")

        store.clear()
        gate.complete(Unit)

        assertEquals(MomentShareEvent.SourceGone, OutlivedMomentShares.outcomes.first())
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
