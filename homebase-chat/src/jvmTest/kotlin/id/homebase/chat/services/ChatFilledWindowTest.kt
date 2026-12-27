@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.DriveSyncPolicy
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.chat.poll.PollDescriptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** What a chat shows of what is on the device, and how it fills itself from the server, which has a message every other day. */
class ChatFilledWindowTest {

    private val conversationId = ChatMessageStreamTestFixture.conversationId
    private val page = PaginatedConversationState.PAGE_SIZE

    /** [at] is by the sender's clock, [arrived] by our server's. */
    private class Sent(val row: Long, val at: Long, val arrived: Long = at) {
        val id: Uuid = Uuid.random()
    }

    /** Answers as odin-core's QueryBatchAsync does, for one chat: by when its messages were sent, or changed for a sync. */
    private inner class Server(count: Int, at: (Int) -> Long = { (it + 1) * STEP }) {
        val messages = MutableList(count) { Sent(row = it + 1L, at = at(it)) }
        val asked = mutableListOf<QueryBatchRequest>()
        var offline = false
        var failAfter = Int.MAX_VALUE
        var failsWith = HttpStatusCode.ServiceUnavailable
        var hold: CompletableDeferred<Unit>? = null
        var holdChat: CompletableDeferred<Unit>? = null
        /** Runs in the middle of a sync: the list of chats is here, the messages aren't. */
        var whileTheNewestAreAsked: suspend () -> Unit = {}
        var answers: (Sent) -> String = { serverMessage(conversationId, it.at, it.id, arrivedAt = it.arrived) }

        val client = HttpClient(MockEngine { http ->
            val request = http.queryBatchRequest()
            asked += request
            if (request.isForTheNewest) whileTheNewestAreAsked()
            hold?.await()
            if (request.resultOptionsRequest.sorting == QueryBatchSortField.UserDate) holdChat?.await()
            if (offline || asked.size > failAfter) respond("", failsWith) else respond(answer(request), HttpStatusCode.OK)
        })

        fun add(at: Long, arrived: Long = at) = Sent(messages.size + 1L, at, arrived).also { messages += it }

        private val QueryBatchRequest.isForTheNewest
            get() = resultOptionsRequest.sorting != QueryBatchSortField.UserDate && queryParams.fileType == null && queryParams.dataType == null

        fun cursors() = asked.map { it.resultOptionsRequest.cursorState?.let(QueryBatchCursor::fromJson) }

        private fun answer(request: QueryBatchRequest): String {
            val options = request.resultOptionsRequest
            val bySent = options.sorting == QueryBatchSortField.UserDate
            if (bySent) assertEquals(QueryBatchSortOrder.NewestFirst to listOf(conversationId), options.ordering to request.queryParams.groupId)
            val cursor = options.cursorState?.let(QueryBatchCursor::fromJson) ?: QueryBatchCursor()
            fun Sent.asCursor() = TimeRowCursor(UnixTimeUtc(if (bySent) at else arrived), row)
            val found = messages
                .filter { request.queryParams.fileType?.contains(ChatProtocol.MessageFileType) != false && request.queryParams.dataType == null }
                .filter { sent -> cursor.paging?.let { sent.asCursor() < it } != false && cursor.stop?.let { sent.asCursor() > it } != false }
                .sortedWith(compareByDescending<Sent> { it.asCursor().time }.thenByDescending { it.row })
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
            if (completeSince != null) app.dbm.withWriteTransaction { ChatFilledFrom.startOver(it, UnixTimeUtc(completeSince), began = UnixTimeUtc.now().addMilliseconds(1)) }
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

    /** One message every other day: when the first and the last were sent, and whether any between them is missing. */
    private fun describe(sentAt: List<Long>) = "${sentAt.size} from ${sentAt.firstOrNull()} to ${sentAt.lastOrNull()}, gaps at " +
        sentAt.zipWithNext().filter { (a, b) -> b - a != STEP }

    private fun after(number: Int) = number * STEP + 500

    private fun from(at: Long, row: Long? = null) = TimeRowCursor(UnixTimeUtc(at), row)

    @Test
    fun aChatWithNothingOnTheDeviceFillsAWindowWhenOpened() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))

        device.open()

        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(after(200) + DAY, 0))), device.server.cursors())
        assertEquals(page, device.server.asked.single().resultOptionsRequest.maxRecords)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.serverHasMoreOlder)
    }

    @Test
    fun oneMessageIsFilledUpToo() = onDevice(Server(200)) { device ->
        device.has(device.server.messages.last(), completeSince = after(199))
        device.open()
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun aFullWindowAsksForNothing() = onDevice(Server(200)) { device ->
        device.has(*device.server.messages.takeLast(100).toTypedArray(), completeSince = after(100))
        device.open()
        assertEquals(emptyList(), device.server.asked)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.hasOlderMessages)
    }

    @Test
    fun aShortChatAsksOnceEver() = onDevice(Server(3)) { device ->
        device.has(completeSince = after(3))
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
        device.has(completeSince = after(200))
        device.open()

        device.scrollUp()
        device.assertShows(device.server.messages.takeLast(2 * page))
        device.scrollUp()

        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(
            listOf<QueryBatchCursor?>(
                QueryBatchCursor(paging = from(after(200) + DAY, 0)), QueryBatchCursor(paging = from(126 * STEP, 126)), QueryBatchCursor(paging = from(51 * STEP, 51)),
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
        device.has(island, messages.last(), completeSince = after(199))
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
        device.has(messages.last(), completeSince = after(199))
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
        device.has(device.server.messages.last(), completeSince = after(199))
        device.server.offline = true

        assertFailsWith<Exception> { device.open() }

        assertNotNull(device.window.olderFromServerFailure)
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(1))

        device.server.offline = false
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertNull(device.window.olderFromServerFailure)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun leavingTheChatIsNoFailure() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.server.hold = CompletableDeferred()
        val opening = async { device.open() }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        opening.cancel()
        opening.join()
        assertNull(device.window.olderFromServerFailure)
        assertFalse(device.window.isLoadingOlderFromServer)
    }

    @Test
    fun aRestartOfflineShowsWhatWasFilledBefore() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], completeSince = after(200))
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
        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(181 * STEP))), device.server.cursors())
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
        device.has(completeSince = after(200))
        device.open()
        device.has(completeSince = after(190))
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
        device.has(messages.last(), completeSince = after(199))
        hold.complete(Unit)
        loading.await()

        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(1))
    }

    @Test
    fun aJumpToAnIslandFillsTheChatDownToItInOneRequest() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        val island = messages[100]
        device.has(island, messages.last(), completeSince = after(399))

        assertEquals(AroundMessage.Shown, device.stream.loadConversationAroundMessage(conversationId, island.id))

        assertEquals(
            listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(after(399) + DAY, 0), stop = from(island.at, 0)), QueryBatchCursor(paging = from(island.at, 0))),
            device.server.cursors(),
        )
        assertEquals(listOf(1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
        assertEquals(from(messages[100 - page].at, 100L - page + 1), device.window.filledFrom)
    }

    @Test
    fun aJumpFurtherThanOneRequestReachesGoesOnWithTheNext() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = after(1299))

        assertEquals(AroundMessage.Shown, device.stream.loadConversationAroundMessage(conversationId, messages[0].id))

        assertEquals(listOf(1000, 1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.take(1 + page / 2))
        assertFalse(device.window.serverHasMoreOlder)
    }

    @Test
    fun aJumpThatFailsKeepsWhatArrived() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = after(1299))
        device.server.failAfter = 1

        assertIs<AroundMessage.NotFilled>(device.stream.loadConversationAroundMessage(conversationId, messages[0].id))

        device.assertShows(messages.takeLast(page))
        assertEquals(from(messages[299].at, 300), device.window.filledFrom)
    }

    @Test
    fun aSavedScrollPositionThatIsAnIslandOpensAtTheNewest() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], messages.last(), completeSince = after(199))

        assertEquals(AroundMessage.NotHere, device.stream.loadConversationAroundMessage(conversationId, messages[10].id, fillFromServer = false))
        assertEquals(AroundMessage.NotHere, device.stream.loadConversationAroundMessage(conversationId, Uuid.random()))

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
        device.has(*messages.takeLast(200).toTypedArray(), completeSince = after(200))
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

    /**
     * What a first sync brings of [device]'s server, stopping at [startingPoint] or at [atMost] messages. Leaves what the chat
     * itself asked for in [Server.asked].
     */
    private suspend fun TestScope.sync(device: Device, startingPoint: Long?, atMost: Int = 1000, bringsAny: Boolean = true) {
        val app = device.app
        val chat = ChatMessageStreamTestFixture.chatDriveId
        val manager = DriveSyncManager(
            DriveQueryProvider(device.server.client, app.credentialsManager), app.credentialsManager, app.eventBus, backgroundScope, app.dbm,
            mandatoryDrives = mapOf(chat to "Chat"),
            driveSyncPolicies = mapOf(
                chat to DriveSyncPolicy(
                    DriveSyncPolicy.FreshStart(
                        first = FileQueryParams(fileType = listOf(ChatProtocol.ConversationFileType)),
                        startingPoint = { startingPoint?.let(::UnixTimeUtc) },
                        stopsAtStartingPoint = startingPoint != null,
                        neverLeftOut = FileQueryParams(dataType = listOf(ChatProtocol.ChatStatusMessageDataType)),
                        neverLeftOutSince = UnixTimeUtc.ZeroTime,
                        onNewestWritten = ChatFilledFrom::startOver,
                        maxFiles = atMost,
                    ),
                ),
            ),
        )
        val refreshed = app.awaitPostSyncRefresh()
        manager.start()
        manager.syncAll()
        if (bringsAny) refreshed.await()
        device.server.asked.removeAll { it.resultOptionsRequest.sorting != QueryBatchSortField.UserDate }
    }

    /** What an app asked for or synced before this was in an earlier millisecond than what comes after it. */
    private fun later() {
        val now = UnixTimeUtc.now()
        while (UnixTimeUtc.now() <= now) Thread.onSpinWait()
    }

    @Test
    fun aChatOpenedWhileTheWebAppSyncsKeepsWhatItAskedFor() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.server.whileTheNewestAreAsked = { device.open() }
        sync(device, startingPoint = after(195))

        device.assertShows(messages.takeLast(page))
        device.open()
        assertEquals(1, device.server.asked.size)
        assertEquals(from(messages[200 - page].at, 200L - page + 1), device.window.filledFrom)

        device.scrollUp()
        assertEquals(2, device.server.asked.size)
        device.assertShows(messages.takeLast(2 * page))
    }

    @Test
    fun aPageStillOnItsWayWhenTheSyncEndsIsShownToo() = onDevice(Server(200)) { device ->
        val hold = CompletableDeferred<Unit>()
        lateinit var opening: Job
        device.server.whileTheNewestAreAsked = {
            device.server.holdChat = hold
            opening = backgroundScope.launch(Dispatchers.Default) { device.open() }
            while (device.server.asked.none { it.resultOptionsRequest.sorting == QueryBatchSortField.UserDate }) kotlinx.coroutines.yield()
        }
        sync(device, startingPoint = after(195))
        device.assertShows(device.server.messages.takeLast(5))

        hold.complete(Unit)
        opening.join()

        device.assertShows(device.server.messages.takeLast(page))
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun aChatOpenedWhileASyncBringsMoreOfItReachesAllOfIt() = listOf(1000, 200).forEach { atMost ->
        onDevice(Server(500)) { device ->
            val messages = device.server.messages
            device.server.whileTheNewestAreAsked = { device.open() }
            sync(device, startingPoint = null, atMost = atMost)
            assertEquals(1, device.server.asked.size)
            device.assertShows(messages.takeLast(page))

            device.scrollUp()
            device.assertShows(messages.takeLast(2 * page))
            assertEquals(1, device.server.asked.size, "they were here")

            while (device.window.messages.first().id != messages[0].id) device.scrollUp()
            assertFalse(device.window.serverHasMoreOlder)
            assertFalse(device.window.hasOlderMessages)
            if (atMost == 1000) assertEquals(1, device.server.asked.size)
        }
    }

    @Test
    fun aChatThatCouldntBeFilledWhileASyncRunsReachesWhatThatBrings() = onDevice(Server(500)) { device ->
        val messages = device.server.messages
        device.server.whileTheNewestAreAsked = {
            device.server.offline = true
            assertFailsWith<Exception> { device.open() }
            device.server.offline = false
        }
        sync(device, startingPoint = null)
        device.assertShows(messages.takeLast(page))
        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page))
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun whatAChatAskedForBeforeThisAttemptSaysNothingAfterIt() = onDevice(Server(200)) { device ->
        val server = device.server
        server.whileTheNewestAreAsked = {
            device.open()
            server.failAfter = 0
        }
        sync(device, startingPoint = after(195), bringsAny = false)
        device.assertShows(server.messages.takeLast(page))

        later()
        server.whileTheNewestAreAsked = {}
        server.failAfter = Int.MAX_VALUE
        // While it was offline: a read marker can have passed most of them.
        repeat(100) { server.add(at = (201 + it) * STEP) }
        sync(device, startingPoint = after(295))
        device.assertShows(server.messages.takeLast(5))
        assertTrue(device.window.serverHasMoreOlder)
    }

    @Test
    fun whatAChatAskedForInAnEarlierRunOfTheAppSaysNothingEither() = onDevice(Server(200)) { device ->
        device.open()
        device.assertShows(device.server.messages.takeLast(page))

        later()
        val again = device.restarted()
        repeat(100) { device.server.add(at = (201 + it) * STEP) }
        sync(again, startingPoint = after(295))
        again.stream.loadConversation(conversationId)
        again.assertShows(device.server.messages.takeLast(5))
    }

    @Test
    fun aJumpSaysWhenItFetchesAndOnlyThen() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], messages.last(), completeSince = after(199))
        val fetching = mutableListOf<Int>()
        device.stream.loadConversationAroundMessage(conversationId, messages.last().id, onFetch = { fetching += device.server.asked.size })
        assertEquals(emptyList(), fetching)
        device.stream.loadConversationAroundMessage(conversationId, messages[10].id, onFetch = { fetching += device.server.asked.size })
        assertEquals(listOf(0), fetching, "before the first request")
    }

    @Test
    fun onlyAFailureThatCanClearUpIsWorthAnotherTry() = onDevice(Server(200)) { device ->
        for ((status, canTryAgain) in listOf(HttpStatusCode.ServiceUnavailable to true, HttpStatusCode.TooManyRequests to true, HttpStatusCode.Forbidden to false)) {
            device.server.failsWith = status
            device.server.offline = true
            assertFailsWith<Exception> { device.open() }
            assertEquals(canTryAgain, device.window.olderFromServerFailure?.canTryAgain, "$status")
        }
    }

    @Test
    fun aMessageFromAClockAheadIsFoundWhenTheChatFirstAsks() = listOf(true, false).forEach { isWeb ->
        onDevice(Server(3)) { device ->
            val server = device.server
            val lastRead = 10 * STEP
            // It came a second before what the sync reaches back to, and says it was sent well after that.
            val ahead = server.add(at = lastRead + 60_000, arrived = lastRead - 1_000)
            val newest = server.add(at = lastRead + 120_000, arrived = lastRead + 30_000)
            if (isWeb) sync(device, startingPoint = lastRead) else sync(device, startingPoint = null, atMost = 1)

            device.stream.loadConversation(conversationId)
            assertEquals(listOf(newest.id), device.window.messages.map { it.id })
            device.stream.fillWindow(conversationId)

            assertEquals(server.messages.map { it.id }, device.window.messages.map { it.id }, "in its place, between the others: $ahead")
            assertEquals(1, server.asked.size, "the first page is asked for from further up, not one more")
        }
    }

    @Test
    fun moreThanAPageWithinThatDayIsReadUntilItsEnd() = onDevice(Server(100)) { device ->
        val server = device.server
        val since = after(100)
        val local = List(100) { server.add(at = since + (it + 1) * 60_000L) }
        val ahead = server.add(at = local[10].at + 1, arrived = since - 1)
        device.has(*local.toTypedArray(), completeSince = since)
        device.stream.loadConversation(conversationId)
        while (device.window.hasOlderMessages) device.stream.loadOlderMessages(conversationId)

        server.failAfter = 1
        assertFailsWith<Exception> { device.stream.loadOlderMessagesFromServer(conversationId) }
        assertEquals(from(since, 0), device.window.filledFrom)
        assertEquals(from(since, 0), ChatFilledFrom.of(device.app.dbm, conversationId), "not past that day yet: the next time starts over")

        server.failAfter = Int.MAX_VALUE
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(listOf(QueryBatchCursor(paging = from(since + DAY, 0))), server.cursors().filterNotNull().filter { it.paging?.row == 0L }.distinct())
        assertEquals(4, server.asked.size)
        assertTrue(device.window.messages.any { it.id == ahead.id })
        // Two pages of 75: 101 of that day, 49 before it.
        assertEquals(150, device.window.messages.size)
        assertEquals(from(server.messages[51].at, 52), device.window.filledFrom)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(5, server.asked.size, "from then on a page is a request")
    }

    @Test
    fun aWindowFromBeforeAFreshStartIsLoadedAgain() = onDevice(Server(100)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(80).toTypedArray(), completeSince = after(20))
        device.open()
        while (device.window.serverHasMoreOlder || device.window.hasOlderMessages) device.scrollUp()
        device.assertShows(messages)

        // Its last request was cut off, so it started over, by now with more in between than it brings.
        val later = List(3) { device.server.add(at = (150 + it) * STEP) }
        device.has(later.last(), completeSince = later.last().at - 500)
        val refreshed = device.app.awaitPostSyncRefresh()
        runCurrent()
        device.app.eventBus.emit(BackendEvent.DriveEvent.Stopped(ChatMessageStreamTestFixture.chatDriveId, 1, BackendEvent.DriveResult.Completed))
        refreshed.await()

        assertEquals(listOf(later.last().id), device.window.messages.map { it.id })
        assertTrue(device.window.serverHasMoreOlder, "or the list says this is where the chat begins")
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(device.server.messages.takeLast(page).map { it.id }, device.window.messages.map { it.id })
    }

    @Test
    fun pagingAWindowFromBeforeAFreshStartLoadsItAgainToo() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        for (scroll in listOf<suspend () -> Unit>({ device.stream.loadOlderMessages(conversationId) }, { device.stream.loadNewerMessages(conversationId) })) {
            device.has(*messages.toTypedArray(), completeSince = 0)
            device.stream.loadConversationAroundMessage(conversationId, messages[100].id)
            device.has(completeSince = after(190))

            scroll()

            device.assertShows(messages.takeLast(10))
            assertEquals(from(after(190), 0), device.window.filledFrom)
        }
    }

    @Test
    fun aWindowThatHoldsNothingFromBeforeAFreshStartOnlyLearnsOfIt() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)
        device.has(completeSince = after(100))
        device.stream.loadOlderMessages(conversationId)
        device.assertShows(messages.takeLast(100))
        assertEquals(from(after(100), 0), device.window.filledFrom)
    }

    @Test
    fun openingAFullChatAgainForgetsAnEarlierFailure() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.open()
        device.server.offline = true
        assertFailsWith<Exception> { device.scrollUp() }
        assertNotNull(device.window.olderFromServerFailure)

        device.stream.fillWindow(conversationId)
        assertNull(device.window.olderFromServerFailure)
        assertEquals(2, device.server.asked.size)
    }

    @Test
    fun aChatsFirstMessagesAreToldOfHoweverTheyAreLoadedAndOldOnesAreNot() = onDevice(Server(200)) { device ->
        val surfaced = mutableListOf<Uuid>()
        device.app.onSurfaced = { messages -> surfaced += messages.map { it.id } }
        device.has(device.server.messages.last(), completeSince = after(199))
        device.stream.loadConversation(conversationId)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(device.server.messages.takeLast(page + 1).map { it.id }.toSet(), surfaced.toSet())
        assertEquals(page + 1, surfaced.size)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(page + 1, surfaced.size)
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val STEP = 2 * DAY
    }
}
