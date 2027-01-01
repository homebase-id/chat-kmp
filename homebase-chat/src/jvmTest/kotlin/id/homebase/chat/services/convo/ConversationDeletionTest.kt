package id.homebase.chat.services.convo

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.XorIdUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private suspend fun ConversationListHarness.deletes(id: Uuid = chat) {
        service.deleteConversation(id)
        stream.onConversationDeleted(id)
        assertNull(stream.getConversationById(id))
    }

    private suspend fun ConversationListHarness.fileWith(archivalStatus: ArchivalStatus): HomebaseFile = fixture.getConversationFile(chat)!!.let {
        it.copy(fileMetadata = it.fileMetadata.copy(
            updated = it.fileMetadata.updated.addMilliseconds(10),
            appData = it.fileMetadata.appData.copy(archivalStatus = archivalStatus),
        ))
    }

    private fun chatFile(id: Uuid) = file(
        id, ChatProtocol.ConversationFileType, OdinSystemSerializer.serialize(ConversationAppDataJson(title = "", recipients = listOf(alice, me))),
        sender = me, updated = base,
    )

    /** The sync also brings a chat of its own: once that one is in the list, the list is loaded anew. */
    private suspend fun ConversationListHarness.syncs(meanwhile: suspend () -> Unit = {}): Uuid {
        val brought = Uuid.random()
        fixture.insertHomebaseFile(chatFile(brought))
        stopped(BackendEvent.DriveResult.Completed, files = 1)
        meanwhile()
        withTimeout(30_000) { stream.conversations.first { it.row(brought) != null } }
        return brought
    }

    private suspend fun ConversationListHarness.takesInWhatCame() {
        val other = Uuid.random()
        arrives(chatFile(other))
        everythingBeforeIsTakenIn(other, alice)
    }

    @Test
    fun startedAgainAfterTheDeletionItIsInTheListAfterASync() = withTheChat {
        deletes()
        arrives(fileWith(ArchivalStatus.Removed))
        takesInWhatCame()
        service.oneOnOneConversationId(alice)
        arrives(fileWith(ArchivalStatus.None))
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
    fun recoveredFromItsDeletedFileItIsInTheListAndStays() = withTheChat {
        deletes()
        fixture.insertHomebaseFile(fileWith(ArchivalStatus.Removed))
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
        fixture.insertHomebaseFile(fileWith(ArchivalStatus.None).let {
            it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(content = "broken")))
        })
        fixture.insertHomebaseFile(chatFile(broken).let {
            it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(content = "broken")))
        })
        syncs()
        assertNull(state)
        withTimeout(5_000) { while (recovered.isEmpty()) delay(1) }
        delay(100)
        assertEquals(listOf(broken), recovered.toList())
    }

    /** Started, the list also writes the share cache, which desktop keeps in the home folder. */
    private fun inAHomeOfItsOwn(test: () -> Unit) {
        val home = createTempDirectory("home").toFile()
        val realHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            test()
        } finally {
            System.setProperty("user.home", realHome)
            home.deleteRecursively()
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
            arrives(fileWith(ArchivalStatus.Removed))
            val brought = syncs()
            assertEquals(ConversationState.Deleted, state)
            offersOnly(brought)
        }
    }

    @Test
    fun aReloadThatReadTheFileBeforeTheDeletionLeavesItAway() = conversationList(me) {
        val chats = List(COUNT) { Uuid.random() }
        chats.forEach { fixture.insertHomebaseFile(chatFile(it)) }
        syncs()
        val longestMs = List(5) {
            val startedAt = System.nanoTime()
            syncs()
            (System.nanoTime() - startedAt) / 1_000_000.0
        }.max()
        val deleted = mutableListOf<Uuid>()
        chats.take(ROUNDS).forEachIndexed { i, id ->
            syncs {
                spin((longestMs * 1_000_000 * i / ROUNDS).toLong())
                stream.onConversationDeleted(id)
                deleted += id
            }
            assertEquals(emptyList(), deleted.filter { stream.getConversationById(it) != null }, "came back in round $i of $ROUNDS")
        }
    }

    private fun spin(ns: Long) {
        val until = System.nanoTime() + ns
        while (System.nanoTime() < until) Thread.onSpinWait()
    }

    private companion object {
        const val COUNT = 400
        const val ROUNDS = 100
    }
}
