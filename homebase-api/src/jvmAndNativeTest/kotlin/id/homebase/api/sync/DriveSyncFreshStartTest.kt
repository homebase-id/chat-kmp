package id.homebase.api.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.Volatile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.uuid.Uuid

private const val LIST = 8888
private const val REGISTRY = 4242
private const val MESSAGE = 7878
private const val STATUS_MESSAGE = 202

/** [DriveSyncPolicy.FreshStart] against a drive that answers as odin-core's QueryBatchAsync does. */
class DriveSyncFreshStartTest {

    private val driveId = Uuid.random()
    private val doneKey = Uuid.parse("00000000-0000-0000-0000-000000000c01")

    private class File(val row: Long, val type: Int, var modified: Long, val dataType: Int) {
        val id: Uuid = Uuid.random()
    }

    /** Its clock stands still unless moved: what changes at [now] is only seen later, as in odin-core. */
    private inner class Drive(var now: Long = 1_000_000) {
        val files = mutableListOf<File>()
        val asked = mutableListOf<QueryBatchRequest>()
        var fails: (nth: Int) -> HttpStatusCode? = { null }
        var onAsked: (nth: Int) -> Unit = {}
        var holds: suspend (nth: Int) -> Unit = {}

        fun add(modified: Long, type: Int = MESSAGE, dataType: Int = 0) = File(files.size + 10L, type, modified, dataType).also { files += it }

        val engine = MockEngine { http ->
            val request = http.sent<QueryBatchRequest>()
            val nth = asked.size
            asked += request
            holds(nth)
            val failure = fails(nth)
            if (failure != null) respond("", failure) else respond(answer(request), HttpStatusCode.OK).also { onAsked(nth) }
        }

        private fun answer(request: QueryBatchRequest): String {
            val options = request.resultOptionsRequest
            assertEquals(QueryBatchSortField.AnyChangeDate, options.sorting)
            val newestFirst = options.ordering == QueryBatchSortOrder.NewestFirst
            val cursor = options.cursorState?.let(QueryBatchCursor::fromJson) ?: QueryBatchCursor()
            val order = compareBy<File>({ it.modified }, { it.row })
            fun File.isPast(limit: TimeRowCursor): Boolean {
                val row = limit.row ?: if (newestFirst) Long.MAX_VALUE else 0L
                val against = compareValuesBy(this, File(row, 0, limit.time.milliseconds, 0), { it.modified }, { it.row })
                return if (newestFirst) against < 0 else against > 0
            }
            val found = files
                .filter { it.modified < now }
                .filter { file -> request.queryParams.fileType?.contains(file.type) != false && request.queryParams.dataType?.contains(file.dataType) != false }
                .filter { file -> cursor.paging?.let { file.isPast(it) } != false }
                .filter { file -> cursor.stop?.let { stop -> !file.isPast(stop) && !(stop.row == file.row && stop.time.milliseconds == file.modified) } != false }
                .sortedWith(if (newestFirst) order.reversed() else order)
            val page = found.take(options.maxRecords)
            val next = QueryBatchCursor(
                paging = page.lastOrNull()?.let { TimeRowCursor(UnixTimeUtc(it.modified), it.row) } ?: cursor.paging,
                stop = cursor.stop,
            )
            return """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":true,"cursorState":${JsonPrimitive(next.toJson())},""" +
                """"searchResults":[${page.joinToString(",") { it.json() }}],"hasMoreRows":${found.size > page.size}}"""
        }

        private fun File.json() = """{"fileId":"$id","driveId":"$driveId","fileState":"active","fileSystemType":"standard",
            "sharedSecretEncryptedKeyHeader":{"encryptionVersion":1,"iv":"AAAAAAAAAAAAAAAAAAAAAA==","encryptedAesKey":"AAAAAAAAAAAAAAAAAAAAAA=="},
            "fileMetadata":{"globalTransitId":"${Uuid.random()}","created":1,"updated":$modified,"isEncrypted":false,"senderOdinId":"a.test",
            "originalAuthor":"a.test","appData":{"uniqueId":"$id","fileType":$type,"dataType":$dataType,"userDate":$modified,"content":"x",
            "archivalStatus":0},"versionTag":"${Uuid.random()}","payloads":[]},"serverMetadata":{"accessControlList":{"requiredSecurityGroup":"owner"},
            "doNotIndex":false,"allowDistribution":true,"fileSystemType":"standard","fileByteCount":1,"originalRecipientCount":0},
            "priority":1,"fileByteCount":1}"""
    }

    private inner class App(val scope: TestScope, val drive: Drive, val db: DatabaseManager) {
        val completeSince = mutableListOf<Long>()
        val began = mutableListOf<UnixTimeUtc>()
        val stopped = mutableListOf<BackendEvent.DriveEvent.Stopped>()
        val progress = mutableListOf<Int>()
        @Volatile var firstPartsWritten = 0
        var whileWriting: () -> Unit = {}
        private val eventBus = EventBus()
        private val credentials = CredentialsManager()
        lateinit var sync: DriveSync

        suspend fun mount(startingPoint: Long?, keeps: Boolean, atMost: Int = 1000): App {
            credentials.setActiveCredentials(
                ApiCredentials.create(OdinId("me.test"), "token", SecureByteArray(ByteArray(16))),
            )
            scope.backgroundScope.launch {
                eventBus.events.collect {
                    if (it is BackendEvent.DriveEvent.Stopped) stopped += it
                    if (it is BackendEvent.DriveEvent.Progress) progress += it.totalCount
                    if (it is BackendEvent.DriveEvent.FirstPartWritten) firstPartsWritten++
                }
            }
            val query = DriveQueryProvider(HttpClient(drive.engine), credentials)
            sync = DriveSync(
                identityId = credentials.requireActiveCredentials().getIdentityId(),
                driveId = driveId, driveQueryProvider = { query }, databaseManager = db, eventBus = eventBus,
                // As the app's scope: a write that fails is the round's to report.
                scope = scope.backgroundScope + SupervisorJob(scope.backgroundScope.coroutineContext.job),
                policy = DriveSyncPolicy(
                    freshStart = DriveSyncPolicy.FreshStart(
                        first = FileQueryParams(fileType = listOf(LIST, REGISTRY)),
                        startingPoint = { files -> startingPoint?.takeIf { files.isNotEmpty() }?.let(::UnixTimeUtc) },
                        stopsAtStartingPoint = !keeps,
                        neverLeftOut = FileQueryParams(dataType = listOf(STATUS_MESSAGE)),
                        neverLeftOutSince = UnixTimeUtc(50),
                        onNewestWritten = { _: OdinDatabase, since, attemptBegan -> whileWriting(); completeSince += since.milliseconds; began += attemptBegan },
                        maxFiles = atMost,
                    ),
                    catchUp = DriveSyncPolicy.CatchUp(doneKey, listOf(FileQueryParams(fileType = listOf(LIST)))),
                ),
            )
            scope.runCurrent()
            return this
        }

        suspend fun round() {
            sync.sync()?.join()
            scope.runCurrent()
        }

        fun cursor() = CursorStorage(db, driveId).loadCursor()

        suspend fun has(file: File) = db.driveMainIndex.selectByIdentityAndDriveAndFile(
            credentials.requireActiveCredentials().getIdentityId(), driveId, file.id,
        ) != null

        suspend fun assertHas(vararg files: File) = files.forEach { assertTrue(has(it), "${it.type} changed at ${it.modified} is missing") }
    }

    private fun with(drive: Drive, database: () -> SqlDriver = { createInMemoryDatabase() }, check: suspend TestScope.(App) -> Unit) {
        val db = DatabaseManager(database)
        runTest { check(App(this, drive, db)) }
        db.close()
    }

    private fun QueryBatchRequest.cursor() = resultOptionsRequest.cursorState?.let(QueryBatchCursor::fromJson)

    private fun assertAsksForTheList(request: QueryBatchRequest) {
        assertEquals(listOf(LIST, REGISTRY), request.queryParams.fileType)
        assertNull(request.cursor())
    }

    private fun assertAsksForTheStatusMessageCatchUp(request: QueryBatchRequest, since: Long) {
        assertEquals(FileQueryParams(dataType = listOf(STATUS_MESSAGE)), request.queryParams)
        assertEquals(QueryBatchSortOrder.OldestFirst, request.resultOptionsRequest.ordering)
        assertEquals(QueryBatchCursor(paging = TimeRowCursor.startOf(UnixTimeUtc(since))), request.cursor(), "all of them: nothing ends it")
    }

    @Test
    fun aDeviceThatKeepsNothingAsksForTheListThenTheChatGroupStatusMessagesThenWhatChangedSinceTheStartingPoint() {
        val drive = Drive()
        val conversation = drive.add(300, LIST)
        val before = drive.add(499)
        val atThatMoment = drive.add(500)
        val newest = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 500, keeps = false).round()

            assertEquals(3, drive.asked.size)
            assertAsksForTheList(drive.asked[0])
            assertAsksForTheStatusMessageCatchUp(drive.asked[1], since = 500)
            val messages = drive.asked[2]
            assertEquals(FileQueryParams(), messages.queryParams)
            assertEquals(QueryBatchSortOrder.NewestFirst, messages.resultOptionsRequest.ordering)
            assertEquals(1000, messages.resultOptionsRequest.maxRecords)
            assertEquals(QueryBatchCursor(stop = TimeRowCursor.startOf(UnixTimeUtc(500))), messages.cursor())
            app.assertHas(conversation, atThatMoment, newest)
            assertTrue(!app.has(before))
            assertEquals(listOf(500L), app.completeSince)
            assertEquals(QueryBatchCursor.fromStartPoint(UnixTimeUtc(700)), app.cursor())
            assertEquals(listOf(1, 3), app.progress, "the list shows once its files are here, before any message")
            assertEquals(BackendEvent.DriveResult.Completed, app.stopped.single().result)
        }
    }

    @Test
    fun aDeviceThatKeepsThemAsksForTheNewestWhateverWasRead() {
        val drive = Drive()
        val all = arrayOf(drive.add(300, LIST), drive.add(400), drive.add(700))
        with(drive) { app ->
            app.mount(startingPoint = 500, keeps = true).round()

            assertEquals(3, drive.asked.size)
            assertAsksForTheList(drive.asked[0])
            assertAsksForTheStatusMessageCatchUp(drive.asked[1], since = 500)
            assertNull(drive.asked[2].cursor())
            app.assertHas(*all)
            assertEquals(listOf(0L), app.completeSince, "the server had no more: there is no gap at all")
        }
    }

    @Test
    fun withNoStartingPointBothTakeTheNewest() = listOf(true, false).forEach { keeps ->
        val drive = Drive()
        drive.add(300, LIST)
        val old = drive.add(100)
        val cut = drive.add(400)
        val newest = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = null, keeps, atMost = 2).round()

            assertNull(drive.asked[2].cursor())
            app.assertHas(cut, newest)
            assertTrue(!app.has(old))
            assertEquals(listOf(401L), app.completeSince)
        }
    }

    @Test
    fun theChatGroupStatusMessagesTheNewestCutOffCameBeforeThemAndNothingIsAskedForAfter() = listOf(true, false).forEach { keeps ->
        val drive = Drive()
        drive.add(200, LIST)
        val beforeStart = drive.add(299, dataType = STATUS_MESSAGE)
        val statusMessages = arrayOf(drive.add(300, dataType = STATUS_MESSAGE), drive.add(350, dataType = STATUS_MESSAGE), drive.add(400, dataType = STATUS_MESSAGE))
        val leftOut = drive.add(380)
        val newest = arrayOf(drive.add(500), drive.add(600), drive.add(700))
        with(drive) { app ->
            app.mount(startingPoint = 300, keeps, atMost = 3).round()

            assertEquals(3, drive.asked.size)
            assertAsksForTheList(drive.asked[0])
            assertAsksForTheStatusMessageCatchUp(drive.asked[1], since = 300)
            assertEquals(QueryBatchSortOrder.NewestFirst, drive.asked[2].resultOptionsRequest.ordering)
            app.assertHas(*statusMessages, *newest)
            assertTrue(!app.has(leftOut) && !app.has(beforeStart))
            assertEquals(listOf(501L), app.completeSince)
            assertEquals(700, app.cursor()?.paging?.time?.milliseconds)
            assertEquals(1, app.firstPartsWritten)
        }
    }

    @Test
    fun aChatGroupStatusMessageTheNewestBringASecondTimeChangesNothing() {
        val drive = Drive()
        drive.add(200, LIST)
        val statusMessage = drive.add(300, dataType = STATUS_MESSAGE)
        val message = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 250, keeps = true).round()

            assertEquals(3, drive.asked.size)
            app.assertHas(statusMessage, message)
            assertEquals(BackendEvent.DriveResult.Completed, app.stopped.single().result)
            assertEquals(3, app.db.driveMainIndex.countAll().toInt(), "the list file, the status message and the message, once each")
            assertEquals(1 + 1 + 3, app.stopped.single().totalCount, "the newest brought the list file and the status message again")
        }
    }

    @Test
    fun whatTheListWaitsForIsWrittenAndSaidWhileTheNewestAreAskedFor() {
        val drive = Drive()
        val conversation = drive.add(200, LIST)
        val statusMessage = drive.add(300, dataType = STATUS_MESSAGE)
        val message = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 250, keeps = true)
            val answer = CompletableDeferred<Unit>()
            drive.holds = { nth -> if (nth == 2) answer.await() }
            val round = app.sync.sync()
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (drive.asked.size < 3 || app.firstPartsWritten < 1) delay(5) } }
            runCurrent()

            app.assertHas(conversation, statusMessage)
            assertTrue(!app.has(message))
            assertEquals(1, app.firstPartsWritten, "said once the list and the chat group status messages are written, while the round goes on")
            assertEquals(emptyList(), app.stopped)
            assertNull(app.cursor())

            answer.complete(Unit)
            round?.join()
            runCurrent()
            app.assertHas(message)
            assertEquals(1, app.firstPartsWritten)
        }
    }

    @Test
    fun theNewestAreAskedForWhileTheLastChatGroupStatusMessagesAreStillWritten() {
        val drive = Drive()
        drive.add(200, LIST)
        val statusMessage = drive.add(300, dataType = STATUS_MESSAGE)
        val writing = CompletableDeferred<Unit>()
        val mayWrite = Mutex(locked = true)
        var writes = 0
        val slowDisk = diskThat { if (++writes == 2 && writing.complete(Unit)) while (!mayWrite.tryLock()) continue }
        with(drive, { slowDisk }) { app ->
            app.mount(startingPoint = 250, keeps = true)
            val round = checkNotNull(app.sync.sync())
            writing.await()
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (drive.asked.size < 3) delay(5) } }
            runCurrent()
            assertEquals(0, app.firstPartsWritten, "not said before it is true")

            mayWrite.unlock()
            round.join()
            runCurrent()
            assertEquals(1, app.firstPartsWritten)
            app.assertHas(statusMessage)
            assertEquals(BackendEvent.DriveResult.Completed, app.stopped.single().result)
        }
    }

    @Test
    fun chatGroupStatusMessagesThatDontFitOneAnswerArePaged() {
        val drive = Drive()
        drive.add(200, LIST)
        val statusMessages = Array(5) { drive.add(300L + it, dataType = STATUS_MESSAGE) }
        drive.add(600)
        drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 250, keeps = false, atMost = 2).round()
            app.assertHas(*statusMessages)
            assertEquals(1 + 3 + 1, drive.asked.size)
        }
    }

    @Test
    fun withNothingEverReadTheChatGroupStatusMessagesGoBackToWhenTheyBeganToCount() {
        val drive = Drive()
        drive.add(200, LIST)
        val tooOld = drive.add(49, dataType = STATUS_MESSAGE)
        val counts = drive.add(50, dataType = STATUS_MESSAGE)
        drive.add(600)
        drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = null, keeps = true, atMost = 2).round()
            app.assertHas(counts)
            assertTrue(!app.has(tooOld))
        }
    }

    @Test
    fun theNextSyncGoesOnFromTheNewestReceivedAndLosesNothing() {
        val drive = Drive(now = 700)
        drive.add(200, LIST)
        val newest = drive.add(699)
        val justNow = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 100, keeps = false).round()
            app.assertHas(newest)
            assertTrue(!app.has(justNow), "our server leaves out what changed in its current millisecond, without a word")

            drive.now = 900
            val sameMillisecond = File(row = 5, MESSAGE, modified = 699, dataType = 0).also { drive.files += it }
            app.round()

            app.assertHas(justNow, sameMillisecond)
            assertEquals(4, drive.asked.size, "with a cursor a sync is one request")
            assertEquals(QueryBatchSortOrder.OldestFirst, drive.asked[3].resultOptionsRequest.ordering)
            assertEquals(QueryBatchCursor.fromStartPoint(UnixTimeUtc(699)), drive.asked[3].cursor())
            assertEquals(1, app.completeSince.size)
        }
    }

    @Test
    fun aChangeSignalledDuringTheStartIsSyncedAfterIt() {
        val drive = Drive()
        drive.add(200, LIST)
        with(drive) { app ->
            app.mount(startingPoint = 100, keeps = false)
            lateinit var late: File
            drive.onAsked = { nth ->
                if (nth == 2) {
                    late = drive.add(drive.now + 1)
                    drive.now += 10
                    app.sync.sync()
                }
            }
            app.round()
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (app.sync.isSyncing()) delay(5) } }
            app.assertHas(late)
            assertEquals(4, drive.asked.size)
        }
    }

    @Test
    fun nothingSinceTheStartingPointStillLeavesACursor() {
        val drive = Drive()
        val conversation = drive.add(300, LIST)
        with(drive) { app ->
            app.mount(startingPoint = 500, keeps = false).round()
            app.assertHas(conversation)
            assertEquals(listOf(500L), app.completeSince)
            assertEquals(QueryBatchCursor.fromStartPoint(UnixTimeUtc(500)), app.cursor())
        }
    }

    @Test
    fun anEmptyDriveStartsOnce() = listOf(true, false).forEach { keeps ->
        val drive = Drive()
        with(drive) { app ->
            app.mount(startingPoint = null, keeps).round()
            assertEquals(listOf(0L), app.completeSince)
            val first = drive.add(100)
            app.round()
            assertEquals(4, drive.asked.size)
            app.assertHas(first)
        }
    }

    @Test
    fun oneCutOffAtAnyRequestSavesNoCursorAndStartsOver() = (0..2).forEach { failing ->
        val drive = Drive()
        drive.add(200, LIST)
        val statusMessage = drive.add(300, dataType = STATUS_MESSAGE)
        drive.add(600)
        drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 250, keeps = true, atMost = 2)
            drive.fails = { if (it == failing) HttpStatusCode.InternalServerError else null }
            app.round()

            val result = app.stopped.single().result
            assertTrue(result is BackendEvent.DriveResult.Aborted, "request $failing: $result")
            assertNull(app.cursor(), "request $failing")
            assertNull(app.db.keyValue.selectByKey(doneKey))
            assertEquals(emptyList(), app.completeSince, "only once the newest are written")
            assertEquals(if (failing == 2) 1 else 0, app.firstPartsWritten, "request $failing")
            advanceTimeBy(1.hours)
            runCurrent()
            assertEquals(failing + 1, drive.asked.size, "nothing asks again by itself")

            drive.asked.clear()
            drive.fails = { null }
            val startedOver = UnixTimeUtc.now()
            lateinit var firstAnswer: UnixTimeUtc
            drive.onAsked = { if (it == 0) firstAnswer = UnixTimeUtc.now() }
            app.round()
            assertTrue(app.began.last() in startedOver..firstAnswer, "each attempt says when it began itself, before it asks")
            assertEquals(3, drive.asked.size)
            assertAsksForTheList(drive.asked[0])
            assertAsksForTheStatusMessageCatchUp(drive.asked[1], since = 250)
            assertNull(drive.asked[2].cursor())
            app.assertHas(statusMessage)
            assertEquals(listOf(601L), app.completeSince)
            assertEquals(BackendEvent.DriveResult.Completed, app.stopped.last().result)
            assertEquals(700, app.cursor()?.paging?.time?.milliseconds)
            assertNotNull(app.db.keyValue.selectByKey(doneKey))
        }
    }

    @Test
    fun theMessagesAndSinceWhenTheyAreCompleteAreOneTransaction() {
        val drive = Drive()
        drive.add(200, LIST)
        val message = drive.add(700)
        with(drive) { app ->
            app.whileWriting = { error("the app was killed") }
            app.mount(startingPoint = 100, keeps = false).round()
            assertEquals(FailureKind.LocalDatabase, (app.stopped.single().result as BackendEvent.DriveResult.Aborted).reason)
            assertTrue(!app.has(message))
            assertNull(app.cursor())
        }
    }

    @Test
    fun theListIsWrittenAndShownWhileTheMessagesAreAskedFor() {
        val drive = Drive()
        val conversation = drive.add(200, LIST)
        val message = drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = 100, keeps = false)
            val answer = CompletableDeferred<Unit>()
            drive.holds = { nth -> if (nth == 2) answer.await() }
            val round = app.sync.sync()
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (drive.asked.size < 3 || !app.has(conversation)) delay(5) } }
            runCurrent()
            assertEquals(listOf(1), app.progress)
            assertTrue(!app.has(message))

            answer.complete(Unit)
            round?.join()
            app.assertHas(message)
        }
    }

    private fun diskThat(onFileWrite: () -> Unit): SqlDriver {
        val inner = createInMemoryDatabase()
        return object : SqlDriver by inner {
            override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
                if ("INTO DriveMainIndex" in sql) onFileWrite()
                return inner.execute(identifier, sql, parameters, binders)
            }
        }
    }

    @Test
    fun aRoundCancelledWhileTheListIsWrittenReportsAfterThat() {
        val drive = Drive()
        val conversation = drive.add(200, LIST)
        val writing = CompletableDeferred<Unit>()
        val mayWrite = Mutex(locked = true)
        val slowDisk = diskThat { if (writing.complete(Unit)) while (!mayWrite.tryLock()) continue }
        with(drive, { slowDisk }) { app ->
            app.mount(startingPoint = 100, keeps = false)
            val round = checkNotNull(app.sync.sync())
            writing.await()
            // The chat group status message catch-up was answered: it waits for the write.
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (drive.asked.size < 2) delay(5); delay(100) } }
            runCurrent()

            round.cancel()
            runCurrent()
            val stoppedBeforeTheWrite = app.stopped.toList()
            mayWrite.unlock()
            round.join()
            runCurrent()

            assertEquals(emptyList(), stoppedBeforeTheWrite)
            app.assertHas(conversation)
            assertEquals(1, app.stopped.single().totalCount)
            assertEquals(BackendEvent.DriveResult.Cancelled, app.stopped.single().result)
        }
    }

    @Test
    fun theListStaysWhenTheMessagesFail() {
        val drive = Drive()
        val conversation = drive.add(200, LIST)
        with(drive) { app ->
            app.mount(startingPoint = 100, keeps = false)
            drive.fails = { if (it == 2) HttpStatusCode.InternalServerError else null }
            app.round()
            app.assertHas(conversation)
            assertEquals(listOf(1), app.progress)
            assertEquals(1, app.stopped.single().totalCount, "which is what the list reloads on")
        }
    }

    @Test
    fun aListOfSeveralPagesCountsAsItComesAndShowsWhenItsAllHere() {
        val drive = Drive()
        repeat(5) { drive.add(200L + it, LIST) }
        with(drive) { app ->
            app.mount(startingPoint = 1000, keeps = false, atMost = 2).round()
            assertEquals(listOf(5), app.progress)
        }
        with(Drive().apply { files += drive.files; fails = { if (it == 2) HttpStatusCode.InternalServerError else null } }) { app ->
            app.mount(startingPoint = 1000, keeps = false, atMost = 2).round()
            assertEquals(emptyList(), app.progress)
            assertEquals(4, app.stopped.single().totalCount, "the list reloads on what did come")
        }
    }

    @Test
    fun aListThatCantBeWrittenEndsTheRoundAsThat() = listOf(null, HttpStatusCode.InternalServerError).forEach { messagesFail ->
        val drive = Drive()
        drive.add(200, LIST)
        val fullDisk = diskThat { error("disk full") }
        with(drive, { fullDisk }) { app ->
            app.mount(startingPoint = 100, keeps = false)
            drive.fails = { if (it == 1) messagesFail else null }
            app.round()
            assertEquals(FailureKind.LocalDatabase, (app.stopped.single().result as BackendEvent.DriveResult.Aborted).reason)
            assertNull(app.cursor())
        }
    }

    @Test
    fun aRefusedDriveIsReportedAsThat() {
        val drive = Drive().apply { fails = { HttpStatusCode.Forbidden } }
        with(drive) { app ->
            app.mount(startingPoint = null, keeps = true).round()
            assertEquals(BackendEvent.DriveResult.PermissionDenied, app.stopped.single().result)
            assertEquals(1, drive.asked.size)
        }
    }

    @Test
    fun aRestartGoesOnFromTheCursor() {
        val drive = Drive()
        drive.add(200, LIST)
        drive.add(700)
        with(drive) { app ->
            app.mount(startingPoint = null, keeps = true).round()
            App(this, drive, app.db).mount(startingPoint = null, keeps = true).round()
            assertEquals(4, drive.asked.size)
            assertEquals(QueryBatchCursor.fromStartPoint(UnixTimeUtc(700)), drive.asked[3].cursor())
        }
    }
}
