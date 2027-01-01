package id.homebase.chat.services.convo

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What the list is refreshed with was read from the database a while ago: a row that changed since keeps its change. */
class ConversationListRefreshTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000

    private fun ConversationListHarness.row(id: Uuid): ConversationUiModel? = stream.getConversationById(id)

    private fun ConversationListHarness.hello(id: Uuid, text: String = "hello", at: Long) = textMessage(id, text, at, alice)

    private suspend fun ConversationListHarness.hasFiles(vararg files: HomebaseFile) = files.forEach { fixture.insertHomebaseFile(it) }

    private suspend fun ConversationListHarness.loads() = stream.runInitialLoad(atStart = false)

    /** [meanwhile] happens to one chat after another, each at another point of a [refresh]; each has to end [right]. */
    private fun whileTheListIsRefreshed(
        before: suspend ConversationListHarness.(Uuid) -> Unit = {},
        refresh: suspend ConversationListHarness.(Uuid) -> Unit = { loads() },
        meanwhile: suspend ConversationListHarness.(Uuid) -> Unit,
        right: (ConversationUiModel?) -> Boolean,
    ) = conversationList(me) {
        List(OTHERS) { conversationFile(Uuid.random(), base) }.forEach { hasFiles(it) }
        val chats = List(ROUNDS) { Uuid.random() }
        chats.forEach { before(it) }
        loads()
        val longestNs = List(10) { i ->
            val startedAt = System.nanoTime()
            refresh(chats[i])
            System.nanoTime() - startedAt
        }.drop(5).max()
        var wrong = 0
        chats.drop(10).forEachIndexed { i, id ->
            val refreshing = scope.async { refresh(id) }
            spin(longestNs * i / (ROUNDS - 10))
            meanwhile(id)
            refreshing.await()
            takesInWhatCame()
            if (!right(row(id))) wrong++
        }
        assertEquals(0, wrong, "of ${ROUNDS - 10} chats")
    }

    @Test
    fun aChatAddedWhileTheChatsAreReadStays() = whileTheListIsRefreshed(
        meanwhile = { arrives(conversationFile(it, base)) },
        right = { it != null },
    )

    @Test
    fun aChatTakenOutWhileTheChatsAreReadStaysAway() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        meanwhile = {
            fixture.dbm.driveMainIndex.deleteBy(fixture.testIdentityId, fixture.chatDriveId, fixture.getConversationFile(it)!!.fileId)
            stream.removeConversation(it)
        },
        right = { it == null },
    )

    @Test
    fun aMessageThatArrivesWhileTheLastOnesAreReadStaysTheLast() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base), hello(it, "older", at = base + 1)) },
        meanwhile = { arrives(hello(it, "newest", at = base + 2)) },
        right = { it?.lastMessage?.text == "newest" },
    )

    @Test
    fun aMessageThatArrivesWhileTheUnreadAreCountedStaysCounted() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        refresh = { stream.enrichAllConversationsWithUnreadCounts("test") },
        meanwhile = { arrives(hello(it, at = base + 1)) },
        right = { it!!.unreadCount > 0 },
    )

    @Test
    fun aMessageThatArrivesWhileTheChatIsReadStaysCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), hello(chat, at = base + 1))
        loads()
        fixture.dbm.chatReadCount.upsertLastReadTime(chat, UnixTimeUtc(base + 1))
        whileTheDatabaseIsBusy {
            // Undispatched: it waits for its count by the time the message arrives.
            val reading = scope.launch(start = CoroutineStart.UNDISPATCHED) { stream.advancedLastRead(chat, Instant.fromEpochMilliseconds(base + 1)) }
            val next = hello(chat, at = base + 2)
            fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(next)))
            awaitList { it.row(chat)?.unreadCount == 2 }
            assertTrue(reading.isActive)
            scope.launch { hasFiles(next) }
        }
        val read = awaitList { it.row(chat)!!.dirty }.row(chat)!!
        assertEquals(base + 1, read.lastRead.toEpochMilliseconds())
        assertTrue(read.unreadCount > 0)
        awaitList { it.row(chat)?.unreadCount == 1 }
    }

    @Test
    fun aChatWhoseFileIsGoneLeavesAtTheNextLoad() = conversationList(me) {
        val (gone, stays) = List(2) { Uuid.random() }
        hasFiles(conversationFile(gone, base), conversationFile(stays, base))
        loads()
        assertEquals(setOf(gone, stays), stream.conversations.value.items.map { it.id }.toSet())

        fixture.dbm.driveMainIndex.deleteBy(fixture.testIdentityId, fixture.chatDriveId, fixture.getConversationFile(gone)!!.fileId)
        loads()
        assertEquals(listOf(stays), stream.conversations.value.items.map { it.id })
    }

    @Test
    fun aChatLoadedOnItsOwnCountsTheMessagesItAlreadyHas() = conversationList(me) {
        loads()
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), hello(chat, at = base + 1), hello(chat, at = base + 2))
        stream.loadConversation(chat)
        awaitList { it.row(chat)?.unreadCount == 2 }
    }

    /** As a draft that is saved does, which read the file before our server took the deletion. */
    @Test
    fun aFileFromBeforeTheDeletionLeavesTheChatDeleted() = conversationList(me) {
        val chat = Uuid.random()
        arrives(conversationFile(chat, base))
        val older = fileWith(chat, ArchivalStatus.None, at = base + 1)
        arrives(fileWith(chat, ArchivalStatus.Removed, at = base + 2))
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }

        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(older)))
        takesInWhatCame()
        assertEquals(ConversationState.Deleted, row(chat)?.conversationState)
    }

    @Test
    fun aFileFromBeforeItWasArchivedLeavesTheChatArchived() = conversationList(me) {
        val chat = Uuid.random()
        arrives(conversationFile(chat, base + 2, localTags = listOf(ChatProtocol.ConversationArchivedTag)))
        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(conversationFile(chat, base + 1))))
        takesInWhatCame()
        assertEquals(ConversationState.Archived, row(chat)?.conversationState)
    }

    private class Recounts : LogWriter() {
        val done = AtomicInteger()
        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            if (message.startsWith("enrichAllConversationsWithUnreadCounts=")) done.incrementAndGet()
        }
    }

    @Test
    fun messagesThatKeepArrivingDoNotKeepItCounting() = conversationList(me) {
        List(OTHERS) { conversationFile(Uuid.random(), base) }.forEach { hasFiles(it) }
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        val arriving = scope.async {
            var at = base
            while (isActive) fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(hello(chat, at = ++at))))
        }
        awaitList { it.row(chat)!!.unreadCount > 0 }
        val recounts = Recounts()
        val writers = Logger.config.logWriterList
        Logger.addLogWriter(recounts)
        try {
            stream.enrichAllConversationsWithUnreadCounts("test")
            delay(4_000)
        } finally {
            Logger.setLogWriters(writers)
        }
        arriving.cancel()
        assertTrue(recounts.done.get() in 1..2, "counted ${recounts.done.get()} times")
    }

    private companion object {
        const val OTHERS = 400
        const val ROUNDS = 110
    }
}
