package id.homebase.chat.services.convo

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Two threads change the list at once: neither undoes the other's change. The list is long, so that they cross. */
class ConversationListCrossingTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis()

    private val ids = List(2_000) { Uuid.random() }

    private fun conversationFile(id: Uuid, at: Long = base, localTags: List<Uuid> = emptyList()) = file(
        id, ChatProtocol.ConversationFileType, OdinSystemSerializer.serialize(ConversationAppDataJson(title = "", recipients = listOf(me, alice))),
        sender = me, updated = at, localTags = localTags,
    )

    private suspend fun ConversationListHarness.hears(vararg files: HomebaseFile) =
        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, files.toList()))

    private fun longList(test: suspend ConversationListHarness.() -> Unit) = conversationList(me) {
        hears(*ids.map { conversationFile(it) }.toTypedArray())
        awaitLong { it.items.size == ids.size }
        test()
    }

    /** Longer than a slow machine needs for all there is to take in. */
    private suspend fun ConversationListHarness.awaitLong(settled: (ConversationsData) -> Boolean) =
        withTimeout(30_000) { stream.conversations.first(settled) }

    private fun ConversationListHarness.row(id: Uuid) = stream.getConversationById(id)!!

    private suspend fun ConversationListHarness.awaitTakenIn(id: Uuid) {
        awaitLong { data -> data.row(id)?.latestMessageTimestamp?.toEpochMilliseconds() == base + COUNT }
    }

    /** Reads the chat and writes that, as its screen and the service do, again and again while [other] goes on. */
    private suspend fun ConversationListHarness.readsStayWhile(other: Deferred<Unit>, id: Uuid) {
        var times = 0L
        suspend fun staysSo(isMarked: Boolean) {
            delay(1)
            val row = row(id)
            assertEquals(times, row.lastRead.toEpochMilliseconds(), "the read time")
            assertEquals(isMarked, row.dirty, "still to be sent, at $times")
            assertEquals(isMarked, row.previewDue, "the preview is due, at $times")
        }
        do {
            times++
            stream.advancedLastRead(id, Instant.fromEpochMilliseconds(times))
            stream.setPreviewDue(id, true)
            staysSo(isMarked = true)
            stream.clearLastReadDirtyIfUnchanged(id, UnixTimeUtc(times))
            stream.setPreviewDue(id, false)
            staysSo(isMarked = false)
        } while (other.isActive)
        other.await()
    }

    @Test
    fun whileMessagesArriveInAnotherChat() = longList {
        val chat = ids.first()
        val arriving = scope.async {
            for (i in 1..COUNT) hears(textMessage(chat, "hello", base + i, alice))
            awaitTakenIn(chat)
        }
        readsStayWhile(arriving, ids.last())
        assertEquals(COUNT, row(chat).unreadCount)
    }

    @Test
    fun whileTheChatIsArchivedAndDeletedAndMessagesBringItBack() = longList {
        val chat = ids.last()
        val arriving = scope.async {
            for (i in 1..COUNT step 4) {
                hears(conversationFile(chat, base + i, localTags = listOf(ChatProtocol.ConversationArchivedTag)))
                hears(textMessage(chat, "hello", base + i + 1, alice))
                hears(conversationFile(chat, base + i + 2).copy(fileState = FileState.Deleted))
                hears(textMessage(chat, "hello", base + i + 3, alice))
            }
            awaitTakenIn(chat)
        }
        readsStayWhile(arriving, chat)
        assertEquals(ConversationState.Active, row(chat).conversationState)
    }

    @Test
    fun whileOtherChatsAreLeftAndDeleted() = longList {
        val (left, removed, deleted) = ids.dropLast(1).chunked(COUNT)
        val leaving = scope.async {
            left.forEach { stream.onConversationLeft(it) }
            removed.forEach { stream.removeConversation(it) }
            deleted.forEach { stream.onConversationDeleted(it) }
        }
        readsStayWhile(leaving, ids.last())
        assertTrue(left.all { row(it).conversationState == ConversationState.Left })
        assertEquals(ids - (removed + deleted).toSet(), stream.conversations.value.items.map { it.id })
    }

    @Test
    fun aChatAddedWhileItsFirstMessageIsHandledGetsTheMessage() = conversationList(me) {
        val recovered = ConcurrentLinkedQueue<Uuid>()
        stream.onRecoverConversation = { id, _ -> recovered += id }
        val chats = ids.take(COUNT)
        chats.forEach { fixture.insertHomebaseFile(conversationFile(it)) }

        // Moved each time towards the two meeting: which of them came first shows in the unread number.
        var headStartNs = 0L
        for (id in chats) {
            val loading = scope.async {
                spin(-headStartNs)
                stream.loadConversation(id)
            }
            spin(headStartNs)
            hears(textMessage(id, "hello", base + 1, alice))
            loading.await()
            withTimeout(30_000) { while (row(id).lastMessage == null && id !in recovered) delay(1) }
            assertEquals("hello", row(id).lastMessage?.text)
            headStartNs += if (row(id).unreadCount == 1) -2_000 else 2_000
        }

        // The message a missing chat is made for isn't counted, one in a chat that is there is.
        val missing = chats.filter { row(it).unreadCount == 0 }
        withTimeout(30_000) { while (recovered.size < missing.size) delay(1) }
        assertEquals(missing.toSet(), recovered.toSet())
    }

    private fun spin(ns: Long) {
        val until = System.nanoTime() + ns
        while (System.nanoTime() < until) Thread.onSpinWait()
    }

    private companion object {
        const val COUNT = 400
    }
}
