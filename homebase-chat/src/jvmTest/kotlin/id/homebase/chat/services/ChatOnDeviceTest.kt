@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.DriveSyncPolicy
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.OdinDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** A chat with a message every other day on a fake server, and a real [ChatMessageStream] on a device that has some of them. */
internal abstract class ChatOnDeviceTest {

    protected val conversationId = ChatMessageStreamTestFixture.conversationId
    protected val page = PaginatedConversationState.PAGE_SIZE

    /** [at] is by the sender's clock, [arrived] by our server's. */
    protected class Sent(val row: Long, val at: Long, val arrived: Long = at) {
        val id: Uuid = Uuid.random()
    }

    /** Answers as odin-core's QueryBatchAsync does, for one chat: by when its messages were sent, or changed for a sync. */
    protected inner class Server(count: Int, at: (Int) -> Long = { (it + 1) * STEP }) {
        val deleted = mutableSetOf<Sent>()
        val messages = MutableList(count) { Sent(row = it + 1L, at = at(it)) }
        // Requests come in from more than one thread, also while a test looks at them.
        val asked = CopyOnWriteArrayList<QueryBatchRequest>()
        var offline = false
        var failAfter = Int.MAX_VALUE
        var failsWith = HttpStatusCode.ServiceUnavailable
        var hold: CompletableDeferred<Unit>? = null
        var holdChat: CompletableDeferred<Unit>? = null
        var beforeAnswering: suspend (nth: Int) -> Unit = {}
        /** Runs in the middle of a sync: the list of chats is here, the messages aren't. */
        var whileTheNewestAreAsked: suspend () -> Unit = {}
        var answers: (Sent) -> String = { serverMessage(conversationId, it.at, it.id, arrivedAt = it.arrived, fileState = if (it in deleted) "deleted" else "active") }

        /** Asked for by its id. */
        val lookups = CopyOnWriteArrayList<Uuid>()
        var holdLookup: CompletableDeferred<Unit>? = null
        /** Not from the identity itself, but from what stands in front of it. */
        var isBehindAProxy = false
        /** Not in this chat. */
        val elsewhere = mutableMapOf<Uuid, String>()

        private suspend fun MockRequestHandleScope.lookUp(id: Uuid): HttpResponseData {
            lookups += id
            holdLookup?.await()
            if (offline) return respond("", failsWith)
            val found = messages.find { it.id == id && it !in deleted }?.let { answers(it) } ?: elsewhere[id]
            return if (found != null) respond(found, HttpStatusCode.OK)
            else respond("""{"status":404,"title":"Not Found"}""", HttpStatusCode.NotFound, if (isBehindAProxy) headersOf() else headersOf("X-Odin-Version", "1"))
        }

        val client = HttpClient(MockEngine { http ->
            if ("/by-uid/" in http.url.encodedPath) return@MockEngine lookUp(Uuid.parse(http.url.encodedPath.substringAfter("/by-uid/").substringBefore('/')))
            val request = http.queryBatchRequest()
            asked += request
            if (request.isForTheNewest) whileTheNewestAreAsked()
            hold?.await()
            beforeAnswering(asked.size)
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
                .filter { sent -> request.queryParams.fileState?.contains(if (sent in deleted) FileState.Deleted else FileState.Active) != false }
                .filter { sent -> cursor.paging?.let { sent.asCursor() < it } != false && cursor.stop?.let { sent.asCursor() > it } != false }
                .sortedWith(compareByDescending<Sent> { it.asCursor().time }.thenByDescending { it.row })
            val answered = found.take(options.maxRecords)
            val next = QueryBatchCursor(paging = answered.lastOrNull()?.asCursor() ?: cursor.paging, stop = cursor.stop)
            return queryBatchAnswer(answered.map { answers(it) }, hasMoreRows = found.size > answered.size, cursor = next)
        }
    }

    protected inner class Device(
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
            if (completeSince == null) CursorStorage(app.dbm, ChatMessageStreamTestFixture.chatDriveId).saveCursor(QueryBatchCursor.fromStartPoint(UnixTimeUtc(1)))
            else app.dbm.withWriteTransaction { ChatFilledFrom.startOver(it, UnixTimeUtc(completeSince), began = UnixTimeUtc.now().addMilliseconds(1)) }
        }

        fun file(sent: Sent) = app.buildMessageFile(sent.at, uniqueId = sent.id)

        suspend fun open() {
            stream.loadConversation(conversationId)
            stream.fillWindow(conversationId)
        }

        suspend fun scrollUp() = if (window.hasOlderMessages) stream.loadOlderMessages(conversationId) else stream.loadOlderMessagesFromServer(conversationId)

        suspend fun scrollUpToTheOldestHere() {
            while (window.hasOlderMessages) stream.loadOlderMessages(conversationId)
        }

        suspend fun restarted() = Device(server, ChatMessageStreamTestFixture.build(scope, httpClient = server.client, inner = database), database, scope)

        suspend fun startsAt() = stream.startsAt(conversationId).first()

        suspend fun shown() = window.shown(startsAt())

        suspend fun assertShows(vararg messages: List<Sent>) = assertEquals(describe(messages.flatMap { it }.map { it.at }), describe(shown().map { it.sqlUserDate.toEpochMilliseconds() }))
    }

    protected fun onDevice(server: Server, check: suspend TestScope.(Device) -> Unit) = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) }
        val device = Device(server, ChatMessageStreamTestFixture.build(this, httpClient = server.client, inner = database), database, this)
        try {
            check(device)
        } finally {
            device.app.close()
        }
    }

    /** One message every other day: when the first and the last were sent, and whether any between them is missing. */
    protected fun describe(sentAt: List<Long>) = "${sentAt.size} from ${sentAt.firstOrNull()} to ${sentAt.lastOrNull()}, gaps at " +
        sentAt.zipWithNext().filter { (a, b) -> b - a != STEP }

    protected fun after(number: Int) = number * STEP + 500

    protected fun from(at: Long, row: Long? = null) = TimeRowCursor(UnixTimeUtc(at), row)

    /**
     * What a first sync brings of [device]'s server, stopping at [startingPoint] or at [atMost] messages. Leaves what the chat
     * itself asked for in [Server.asked].
     */
    protected suspend fun TestScope.sync(device: Device, startingPoint: Long?, atMost: Int = 1000, bringsAny: Boolean = true) {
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

    /** [files] pushed live to [device], and taken in by the chat that is open. */
    protected suspend fun TestScope.comesLive(device: Device, files: List<HomebaseFile>, surfacing: Int = files.size) {
        files.forEach { device.app.commit(it) }
        val surfaced = CompletableDeferred<Unit>()
        device.app.onSurfaced = { if (it.size == surfacing) surfaced.complete(Unit) }
        runCurrent()
        device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, files))
        surfaced.await()
    }

    /** What an app asked for or synced before this was in an earlier millisecond than what comes after it. */
    protected fun later() {
        val now = UnixTimeUtc.now()
        while (UnixTimeUtc.now() <= now) Thread.onSpinWait()
    }

    protected companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val STEP = 2 * DAY
    }
}
