package id.homebase.chat.services.convo

import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.chat.TestTempDirs
import id.homebase.chat.conversationlist.ConversationLifecycleHandler
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.ConversationListUiEvent
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.XorIdUtil
import id.homebase.core.contacts.ContactConnectionState
import id.homebase.core.contacts.ContactUiModel
import id.homebase.resources.MR
import id.homebase.resources.chat_conversation_deleted_confirmation
import id.homebase.resources.chat_error_delete_conversation
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** A chat being deleted stays away until its file says it is deleted; from then on the file decides. */
class ConversationDeletionTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000
    private val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)

    private fun withTheChat(test: suspend ConversationListHarness.() -> Unit) = conversationList(me) {
        fixture.seedOneOnOne(other = alice.domainName, conversationId = chat)
        stream.loadConversation(chat)
        test()
    }

    private val ConversationListHarness.state get() = stream.getConversationById(chat)?.conversationState

    private suspend fun ConversationListHarness.deletes() {
        service.deleteConversation(chat)
        assertNull(state)
    }

    /** The sync also brings a chat of its own: once that one is in the list, the list is loaded anew. */
    private suspend fun ConversationListHarness.syncs(meanwhile: suspend () -> Unit = {}): Uuid {
        val brought = Uuid.random()
        fixture.insertHomebaseFile(conversationFile(brought, base))
        stopped(BackendEvent.DriveResult.Completed, files = 1)
        meanwhile()
        withTimeout(30_000) { stream.conversations.first { it.row(brought) != null } }
        return brought
    }

    @Test
    fun startedAgainAfterTheDeletionItIsInTheListAfterASync() = withTheChat {
        deletes()
        arrives(fileWith(chat, ArchivalStatus.Removed))
        takesInWhatCame()
        service.oneOnOneConversationId(alice)
        arrives(fileWith(chat, ArchivalStatus.None))
        awaitList { it.row(chat)?.conversationState == ConversationState.Active }

        syncs()
        assertEquals(ConversationState.Active, state)
    }

    @Test
    fun startedAgainWhileTheDeletionIsUnderWayItIsInTheListAndStays() = withTheChat {
        deletes()
        service.oneOnOneConversationId(alice)
        assertEquals(ConversationState.Active, state)

        syncs()
        assertEquals(ConversationState.Active, state)
    }

    /** One only this device had leaves no file that could say it is deleted. */
    @Test
    fun startedAgainWithoutAFileItIsInTheListAndStays() = conversationList(me) {
        fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, chat, listOf(me, alice), isGroup = false, title = "")
        stream.loadConversation(chat)
        deletes()
        assertNull(fixture.getConversationFile(chat))
        service.oneOnOneConversationId(alice)
        assertEquals(ConversationState.Active, state)

        syncs()
        assertEquals(ConversationState.Active, state)
    }

    @Test
    fun oneOnlyThisDeviceHadComesBackWithTheNextMessage() = conversationList(me) {
        stream.onRecoverConversation = { id, author -> service.recoverConversation(id, author) }
        fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, chat, listOf(me, alice), isGroup = false, title = "")
        stream.loadConversation(chat)
        deletes()
        arrives(text(chat, alice, base))
        awaitList { it.row(chat)?.name == alice.domainName }

        syncs()
        assertEquals(ConversationState.Active, state)
    }

    @Test
    fun aDeletedMessageMakesNoChat() = conversationList(me) {
        val recovered = ConcurrentLinkedQueue<Uuid>()
        stream.onRecoverConversation = { id, _ -> recovered += id }
        arrives(text(chat, alice, base).copy(fileState = FileState.Deleted))
        takesInWhatCame()
        assertNull(state)

        // Started after any for the message, and seen here.
        arrives(text(Uuid.random(), alice, base))
        withTimeout(5_000) { while (recovered.isEmpty()) delay(1) }
        assertTrue(chat !in recovered)
    }

    @Test
    fun recoveredFromItsDeletedFileItIsInTheListAndStays() = withTheChat {
        deletes()
        fixture.insertHomebaseFile(fileWith(chat, ArchivalStatus.Removed))
        service.recoverConversation(chat, originalAuthor = alice)
        assertEquals(ConversationState.Active, state)

        syncs()
        assertEquals(ConversationState.Active, state)
    }

    @Test
    fun aDraftSavedWhileTheDeletionIsUnderWayLeavesItAway() = withTheChat {
        deletes()
        service.updateLocalDraft(chat, "typed while closing")
        takesInWhatCame()
        assertNull(state)
    }

    @Test
    fun aSyncWhileTheDeletionIsUnderWayLeavesItAway() = withTheChat {
        deletes()
        syncs()
        assertNull(state)
    }

    @Test
    fun aMessageWhileTheDeletionIsUnderWayLeavesItAway() = withTheChat {
        val recovered = ConcurrentLinkedQueue<Uuid>()
        stream.onRecoverConversation = { id, _ -> recovered += id }
        deletes()
        arrives(text(chat, alice, base))
        takesInWhatCame()
        assertNull(state)

        // Started after any for the message, and seen here.
        arrives(text(Uuid.random(), alice, base))
        withTimeout(5_000) { while (recovered.isEmpty()) delay(1) }
        assertTrue(chat !in recovered)
    }

    @Test
    fun aBrokenChatBeingDeletedIsNotRecoveredByASync() = withTheChat {
        val recovered = ConcurrentLinkedQueue<Uuid>()
        stream.onRecoverConversation = { id, _ -> recovered += id }
        deletes()
        val broken = Uuid.random()
        for (id in listOf(chat, broken)) fixture.insertHomebaseFile(conversationFile(id, base, content = "broken"))
        syncs()
        assertNull(state)
        withTimeout(5_000) { while (recovered.isEmpty()) delay(1) }
        delay(100)
        assertEquals(listOf(broken), recovered.toList())
    }

    /** Started, the list also writes the share cache, which desktop keeps in the home folder. */
    private fun inAHomeOfItsOwn(test: () -> Unit) {
        val realHome = System.getProperty("user.home")
        System.setProperty("user.home", TestTempDirs.create("home"))
        try {
            test()
        } finally {
            System.setProperty("user.home", realHome)
        }
    }

    @Test
    fun onceDeletedItIsNoPlaceToShareTo() = inAHomeOfItsOwn {
        withTheChat {
            suspend fun offersOnly(id: Uuid) = withTimeout(5_000) {
                stream.shareableConversations.first { offered -> offered.any { it.id == id.toString() } }
            }.let { offered -> assertEquals(listOf(id.toString()), offered.map { it.id }) }

            stream.start()
            offersOnly(chat)

            deletes()
            arrives(fileWith(chat, ArchivalStatus.Removed))
            val brought = syncs()
            assertEquals(ConversationState.Deleted, state)
            offersOnly(brought)
        }
    }

    /** Deletes [chats] one by one while the list is loaded anew, each at another point of the load; [stays] says how it has to end. */
    private fun whileTheListIsLoaded(
        before: suspend ConversationListHarness.(Uuid) -> Unit = {},
        meanwhile: suspend ConversationListHarness.(Uuid) -> Unit,
        stays: (ConversationState?) -> Boolean,
    ) = conversationList(me) {
        val chats = List(COUNT) { Uuid.random() }
        chats.forEach { fixture.insertHomebaseFile(conversationFile(it, base)) }
        syncs()
        val longestMs = List(5) {
            val startedAt = System.nanoTime()
            syncs()
            (System.nanoTime() - startedAt) / 1_000_000.0
        }.max()
        chats.take(ROUNDS).forEachIndexed { i, id ->
            before(id)
            syncs {
                spin((longestMs * 1_000_000 * i / ROUNDS).toLong())
                meanwhile(id)
            }
            takesInWhatCame()
            val wrong = chats.take(i + 1).map { stream.getConversationById(it)?.conversationState }.filterNot(stays)
            assertEquals(emptyList(), wrong, "in round $i of $ROUNDS")
        }
    }

    @Test
    fun aReloadThatReadTheFileBeforeTheDeletionLeavesItAway() = whileTheListIsLoaded(
        meanwhile = { stream.onConversationDeleted(it) },
        stays = { it == null },
    )

    @Test
    fun aReloadThatReadTheFileBeforeTheServerTookTheDeletionLeavesItDeleted() = whileTheListIsLoaded(
        before = { stream.onConversationDeleted(it) },
        meanwhile = { arrives(fileWith(it, ArchivalStatus.Removed)) },
        stays = { it == ConversationState.Deleted },
    )

    /** Confirms "Leave & delete" for [group] as its row is now, and returns what the user is told. */
    private suspend fun ConversationListHarness.leavesAndDeletes(group: Uuid): ConversationListUiEvent {
        val told = CompletableDeferred<ConversationListUiEvent>()
        val members = listOf(ContactUiModel.fallbackFor(alice).copy(connectionState = ContactConnectionState.Connected))
        val row = EnrichedConversationUiModel(stream.getConversationById(group)!!, members, missingConnections = emptyList())
        ConversationLifecycleHandler(
            scope = scope,
            uiState = MutableStateFlow(ConversationListUiState(activeConversations = persistentListOf(row))),
            messagesUiState = MutableStateFlow(MessageListUiState()),
            messageInputTextState = RichTextState(),
            conversationService = service,
            conversationStream = stream,
            credentialsManager = fixture.credentialsManager,
            reportUrlFor = { "" },
            sendEvent = told::complete,
            dispatch = {},
        ).handleConfirmLeaveAndDeleteConversation(ConversationListUiAction.ConfirmLeaveAndDeleteConversation(group))
        return withTimeout(5_000) { told.await() }
    }

    @Test
    fun anArchivedGroupIsLeftAndDeletedAsAnActiveOne() {
        for (isArchived in listOf(false, true)) conversationList(me) {
            suspend fun group(vararg admins: OdinId) = fixture.seedGroup(
                others = listOf(alice.domainName),
                adminDomains = admins.map { it.domainName },
                localTags = listOfNotNull(ChatProtocol.ConversationArchivedTag.takeIf { isArchived }),
            ).also {
                stream.loadConversation(it)
                assertEquals(if (isArchived) ConversationState.Archived else ConversationState.Active, stream.getConversationById(it)?.conversationState)
            }
            fun left() = fixture.statusMessageSender.calls.filter { it.statusMessage.statusMessage == StatusMessage.ConversationMemberLeft }.map { it.conversationId }

            val ours = group(me)
            val onlyAdmin = IllegalStateException("You are the only admin. Assign another admin before leaving.")
            assertEquals(ConversationListUiEvent.ShowErrorMessage(MR.string.chat_error_delete_conversation, onlyAdmin), leavesAndDeletes(ours))
            assertEquals(emptyList(), left())
            assertNotNull(stream.getConversationById(ours))

            val both = group(me, alice)
            assertEquals(ConversationListUiEvent.ShowInfoMessage(MR.string.chat_conversation_deleted_confirmation), leavesAndDeletes(both))
            assertEquals(listOf(both), left())
            assertNull(stream.getConversationById(both))
        }
    }

    private companion object {
        const val COUNT = 400
        const val ROUNDS = 100
    }
}
