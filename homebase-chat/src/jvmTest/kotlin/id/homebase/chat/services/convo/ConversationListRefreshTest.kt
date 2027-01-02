package id.homebase.chat.services.convo

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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

    @Test
    fun aChatAddedWhileTheChatsAreReadStays() = whileTheListIsRefreshed(
        meanwhile = { arrives(conversationFile(it, base)) },
        right = { it != null },
    )

    @Test
    fun aChatTakenOutWhileTheChatsAreReadStaysAway() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        meanwhile = {
            fixture.removeConversationFile(it)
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

    /** [next] is heard, and its row has it, while a [count] asked for before waits for the database; back once that is done. */
    private suspend fun ConversationListHarness.isHeardWhileCounting(next: HomebaseFile, count: suspend () -> Unit) {
        lateinit var counting: Job
        whileTheDatabaseIsBusy {
            // Undispatched: the count has begun before the message comes.
            counting = scope.launch(start = CoroutineStart.UNDISPATCHED) { count() }
            hears(next)
            awaitList { it.row(next.fileMetadata.appData.groupId!!)?.latestMessageTimestamp?.toEpochMilliseconds() == next.sqlUserDateMs() }
            assertTrue(counting.isActive)
            scope.launch { hasFiles(next) }
        }
        counting.join()
    }

    @Test
    fun aMessageThatArrivesWhileTheUnreadAreCountedStaysCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        isHeardWhileCounting(hello(chat, at = base + 1)) { stream.enrichAllConversationsWithUnreadCounts("test") }
        assertEquals(1, row(chat)?.unreadCount)
    }

    @Test
    fun aMessageThatArrivesWhileTheChatIsReadStaysCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), hello(chat, at = base + 1))
        loads()
        fixture.dbm.chatReadCount.upsertLastReadTime(chat, UnixTimeUtc(base + 1))
        isHeardWhileCounting(hello(chat, at = base + 2)) { stream.advancedLastRead(chat, Instant.fromEpochMilliseconds(base + 1)) }
        val read = row(chat)!!
        assertTrue(read.dirty)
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

        fixture.removeConversationFile(gone)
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

        hears(older)
        takesInWhatCame()
        assertEquals(ConversationState.Deleted, row(chat)?.conversationState)
    }

    private class Recounts : LogWriter() {
        val done = AtomicInteger()
        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            if (message.startsWith("enrichAllConversationsWithUnreadCounts=")) done.incrementAndGet()
        }
    }

    @Test
    fun messagesThatKeepArrivingDoNotKeepItCounting() = conversationList(me) {
        repeat(400) { hasFiles(conversationFile(Uuid.random(), base)) }
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        val arriving = scope.async {
            var at = base
            while (isActive) hears(hello(chat, at = ++at))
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
}
