@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.chat.poll.PollDescriptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** What a chat shows of what is on the device, and how it fills itself from the server, which has a message a second. */
class ChatFilledWindowTest {

    private val conversationId = ChatMessageStreamTestFixture.conversationId
    private val page = PaginatedConversationState.PAGE_SIZE

    private class Sent(val row: Long, val at: Long) {
        val id: Uuid = Uuid.random()
    }

    /** Answers as odin-core's QueryBatchAsync does, for one chat sorted by when its messages were sent. */
    private inner class Server(count: Int, at: (Int) -> Long = { (it + 1) * 1000L }) {
        val messages = List(count) { Sent(row = it + 1L, at = at(it)) }
        val asked = mutableListOf<QueryBatchRequest>()
        var offline = false
        var failAfter = Int.MAX_VALUE
        var hold: CompletableDeferred<Unit>? = null
        var answers: (Sent) -> String = { serverMessage(conversationId, it.at, it.id) }

        val client = HttpClient(MockEngine { http ->
            val request = http.queryBatchRequest()
            asked += request
            hold?.await()
            if (offline || asked.size > failAfter) respond("", HttpStatusCode.ServiceUnavailable) else respond(answer(request), HttpStatusCode.OK)
        })

        fun cursors() = asked.map { it.resultOptionsRequest.cursorState?.let(QueryBatchCursor::fromJson) }

        private fun answer(request: QueryBatchRequest): String {
            val options = request.resultOptionsRequest
            assertEquals(QueryBatchSortField.UserDate to QueryBatchSortOrder.NewestFirst, options.sorting to options.ordering)
            assertEquals(listOf(conversationId), request.queryParams.groupId)
            val cursor = options.cursorState?.let(QueryBatchCursor::fromJson) ?: QueryBatchCursor()
            fun Sent.asCursor() = TimeRowCursor(UnixTimeUtc(at), row)
            val found = messages
                .filter { sent -> cursor.paging?.let { sent.asCursor() < it } != false && cursor.stop?.let { sent.asCursor() > it } != false }
                .sortedWith(compareBy({ it.at }, { it.row })).reversed()
            val answered = found.take(options.maxRecords)
            val next = QueryBatchCursor(paging = answered.lastOrNull()?.asCursor() ?: cursor.paging, stop = cursor.stop)
            return queryBatchAnswer(answered.map { answers(it) }, hasMoreRows = found.size > answered.size, cursor = next)
        }
    }

    private inner class Device(
        val server: Server,
        val app: ChatMessageStreamTestFixture,
        private val database: JdbcSqliteDriver,
        private val scope: TestScope,
    ) {
        val stream get() = app.stream
        val window get() = checkNotNull(stream.window(conversationId))

        /** What the first sync brought: everything since [completeSince], null for a device that synced before that was kept. */
        suspend fun has(vararg messages: Sent, completeSince: Long?) {
            messages.forEach { app.commit(file(it)) }
            if (completeSince != null) app.dbm.withWriteTransaction { ChatFilledFrom.startOver(it, UnixTimeUtc(completeSince)) }
        }

        fun file(sent: Sent) = app.buildMessageFile(sent.at, uniqueId = sent.id)

        suspend fun open() {
            stream.loadConversation(conversationId)
            stream.fillWindow(conversationId)
        }

        suspend fun scrollUp() = if (window.hasOlderMessages) stream.loadOlderMessages(conversationId) else stream.loadOlderMessagesFromServer(conversationId)

        suspend fun restarted() = Device(server, ChatMessageStreamTestFixture.build(scope, httpClient = server.client, inner = database), database, scope)

        fun assertShows(vararg messages: List<Sent>) = assertEquals(describe(messages.flatMap { it }.map { it.at }), describe(window.messages.map { it.sqlUserDate.toEpochMilliseconds() }))
    }

    private fun onDevice(server: Server, check: suspend TestScope.(Device) -> Unit) = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) }
        val device = Device(server, ChatMessageStreamTestFixture.build(this, httpClient = server.client, inner = database), database, this)
        try {
            check(device)
        } finally {
            device.app.close()
        }
    }

    /** One message a second: when the first and the last were sent, and whether any between them is missing. */
    private fun describe(sentAt: List<Long>) = "${sentAt.size} from ${sentAt.firstOrNull()} to ${sentAt.lastOrNull()}, gaps at " +
        sentAt.zipWithNext().filter { (a, b) -> b - a != 1000L }

    private fun from(at: Long, row: Long? = null) = TimeRowCursor(UnixTimeUtc(at), row)

    @Test
    fun aChatWithNothingOnTheDeviceFillsAWindowWhenOpened() = onDevice(Server(200)) { device ->
        device.has(completeSince = 200_500)

        device.open()

        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(200_500, 0))), device.server.cursors())
        assertEquals(page, device.server.asked.single().resultOptionsRequest.maxRecords)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.serverHasMoreOlder)
    }

    @Test
    fun oneMessageIsFilledUpToo() = onDevice(Server(200)) { device ->
        device.has(device.server.messages.last(), completeSince = 199_500)
        device.open()
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun aFullWindowAsksForNothing() = onDevice(Server(200)) { device ->
        device.has(*device.server.messages.takeLast(100).toTypedArray(), completeSince = 100_500)
        device.open()
        assertEquals(emptyList(), device.server.asked)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.hasOlderMessages)
    }

    @Test
    fun aShortChatAsksOnceEver() = onDevice(Server(3)) { device ->
        device.has(completeSince = 5_000)
        device.open()
        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)

        device.restarted().open()
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun whenTheFirstSyncGotAllThereIsNothingToAskFor() = onDevice(Server(3)) { device ->
        device.has(*device.server.messages.toTypedArray(), completeSince = 0)
        device.open()
        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun scrollingUpLoadsWindowAfterWindowToTheStart() = onDevice(Server(200)) { device ->
        device.has(completeSince = 200_500)
        device.open()

        device.scrollUp()
        device.assertShows(device.server.messages.takeLast(2 * page))
        device.scrollUp()

        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(
            listOf<QueryBatchCursor?>(
                QueryBatchCursor(paging = from(200_500, 0)), QueryBatchCursor(paging = from(126_000, 126)), QueryBatchCursor(paging = from(51_000, 51)),
            ),
            device.server.cursors(),
        )
        device.scrollUp()
        assertEquals(3, device.server.asked.size)
    }

    @Test
    fun anIslandIsHiddenUntilTheChatIsFilledPastIt() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        val island = messages[100]
        device.has(island, messages.last(), completeSince = 199_500)
        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(1))

        device.stream.fillWindow(conversationId)
        device.assertShows(messages.takeLast(page + 1))
        assertTrue(device.stream.fetchMessages(conversationId).records.any { it.id == island.id }, "search and the rest still find it")

        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page + 1))
    }

    @Test
    fun anEditOfAnIslandDoesntBringItIntoTheOpenChat() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages.last(), completeSince = 199_500)
        device.open()
        val surfaced = CompletableDeferred<Unit>()
        val edited = listOf(messages[10], messages.last()).map { device.file(it) }
        device.app.onSurfaced = { if (it.size == edited.size) surfaced.complete(Unit) }

        runCurrent()
        device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, edited))
        surfaced.await()

        device.assertShows(messages.takeLast(page + 1))
        assertEquals(edited[1].fileId, device.window.messages.last().fileId, "an edit of one it shows does")
    }

    @Test
    fun aFailedLoadWaitsForTryAgain() = onDevice(Server(200)) { device ->
        device.has(device.server.messages.last(), completeSince = 199_500)
        device.server.offline = true

        assertFailsWith<Exception> { device.open() }

        assertTrue(device.window.olderFromServerFailed)
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(1))

        device.server.offline = false
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertFalse(device.window.olderFromServerFailed)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun leavingTheChatIsNoFailure() = onDevice(Server(200)) { device ->
        device.has(completeSince = 200_500)
        device.server.hold = CompletableDeferred()
        val opening = async { device.open() }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        opening.cancel()
        opening.join()
        assertFalse(device.window.olderFromServerFailed)
        assertFalse(device.window.isLoadingOlderFromServer)
    }

    @Test
    fun aRestartOfflineShowsWhatWasFilledBefore() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], completeSince = 200_500)
        device.open()
        device.scrollUp()

        device.server.offline = true
        val again = device.restarted()
        again.open()
        again.scrollUp()
        again.assertShows(messages.takeLast(2 * page))
        assertEquals(2, device.server.asked.size)
    }

    @Test
    fun aDeviceThatSyncedBeforeThisPagesFromItsOldestMessage() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(20).toTypedArray(), completeSince = null)
        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(20))
        assertNull(device.window.filledFrom)
        assertTrue(device.window.serverHasMoreOlder)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(181_000))), device.server.cursors())
        device.scrollUp()
        // Of the first page one was here already: without a row, ours asks for the anchor's millisecond too.
        device.assertShows(messages.takeLast(20 + 2 * page - 1))
    }

    @Test
    fun moreMessagesOfOneMillisecondThanAPageDontRepeatForever() = onDevice(Server(200) { 7_000L }) { device ->
        device.has(completeSince = 8_000)
        device.open()
        repeat(2) { device.scrollUp() }
        assertEquals(3, device.server.asked.size)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(200, device.window.messages.distinctBy { it.id }.size)
    }

    @Test
    fun aFreshSyncStartsAllChatsOver() = onDevice(Server(200)) { device ->
        device.has(completeSince = 200_500)
        device.open()
        device.has(completeSince = 190_500)
        device.stream.loadConversation(conversationId)
        device.assertShows(device.server.messages.takeLast(10))
    }

    @Test
    fun aPageAskedForBeforeAFreshSyncDoesntHideTheGapItLeft() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[99], completeSince = null)
        device.stream.loadConversation(conversationId)
        val hold = CompletableDeferred<Unit>().also { device.server.hold = it }
        val loading = async { device.stream.loadOlderMessagesFromServer(conversationId) }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        device.has(messages.last(), completeSince = 199_500)
        hold.complete(Unit)
        loading.await()

        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(1))
    }

    @Test
    fun aJumpToAnIslandFillsTheChatDownToItInOneRequest() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        val island = messages[100]
        device.has(island, messages.last(), completeSince = 399_500)

        assertTrue(device.stream.loadConversationAroundMessage(conversationId, island.id))

        assertEquals(
            listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(399_500, 0), stop = from(island.at, 0)), QueryBatchCursor(paging = from(island.at, 0))),
            device.server.cursors(),
        )
        assertEquals(listOf(1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
        assertEquals(from(messages[100 - page].at, 100L - page + 1), device.window.filledFrom)
    }

    @Test
    fun aJumpFurtherThanOneRequestReachesGoesOnWithTheNext() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = 1_299_500)

        assertTrue(device.stream.loadConversationAroundMessage(conversationId, messages[0].id))

        assertEquals(listOf(1000, 1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.take(1 + page / 2))
        assertFalse(device.window.serverHasMoreOlder)
    }

    @Test
    fun aJumpThatFailsKeepsWhatArrived() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = 1_299_500)
        device.server.failAfter = 1

        assertFalse(device.stream.loadConversationAroundMessage(conversationId, messages[0].id))

        device.assertShows(messages.takeLast(page))
        assertEquals(from(messages[299].at, 300), device.window.filledFrom, "the 1,000 that came, below the one that was here")
    }

    @Test
    fun aSavedScrollPositionThatIsAnIslandOpensAtTheNewest() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], messages.last(), completeSince = 199_500)

        assertFalse(device.stream.loadConversationAroundMessage(conversationId, messages[10].id, fillFromServer = false))

        assertEquals(emptyList(), device.server.asked)
        device.assertShows(messages.takeLast(1))
    }

    @Test
    fun whatFillingAnOpenedChatBringsIsPinnedAsWhatWasHere() = runTest {
        val poll = Server(5)
        val pinned = poll.messages[1]
        val question = poll.messages[2]
        poll.answers = {
            when (it) {
                pinned -> serverMessage(conversationId, it.at, it.id, localTags = listOf(ChatProtocol.MessagePinnedTag))
                question -> serverMessage(
                    conversationId, it.at, it.id, dataType = ChatProtocol.ChatPollMessageDataType,
                    content = OdinSystemSerializer.serialize(PollDescriptor("Lunch?", listOf("yes", "no"))),
                )
                else -> serverMessage(conversationId, it.at, it.id)
            }
        }
        val autoPinned = mutableListOf<Uuid>()
        val surfaced = mutableListOf<Uuid>()
        val app = ChatMessageStreamTestFixture.build(this, httpClient = poll.client, pinMessage = { autoPinned += it })
        app.onSurfaced = { messages -> surfaced += messages.map { it.id } }
        app.commit(app.buildMessageFile(poll.messages.last().at, uniqueId = poll.messages.last().id))

        app.stream.loadConversation(conversationId)
        app.stream.fillWindow(conversationId)

        assertEquals(listOf(question.id), autoPinned)
        assertEquals(listOf(pinned.id), app.stream.observePinnedMessages(conversationId).first { it.isNotEmpty() }.map { it.id })
        assertEquals(poll.messages.map { it.id }.toSet(), surfaced.toSet())
        assertEquals(5, surfaced.size, "each once: the one that was here isn't told of again")
        app.close()
    }

    @Test
    fun aPageThatLandsAfterAJumpDoesntJoinTheOtherWindow() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(200).toTypedArray(), completeSince = 200_500)
        device.stream.loadConversation(conversationId)
        while (device.window.hasOlderMessages) device.stream.loadOlderMessages(conversationId)
        val hold = CompletableDeferred<Unit>().also { device.server.hold = it }
        val loading = async { device.stream.loadOlderMessagesFromServer(conversationId) }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        device.stream.loadConversationAroundMessage(conversationId, messages[350].id)

        hold.complete(Unit)
        loading.await()

        device.assertShows(messages.subList(350 - page / 2, 351 + page / 2))
        assertFalse(device.window.isLoadingOlderFromServer)
        device.scrollUp()
        device.assertShows(messages.subList(350 - page / 2 - page, 351 + page / 2))
    }
}
