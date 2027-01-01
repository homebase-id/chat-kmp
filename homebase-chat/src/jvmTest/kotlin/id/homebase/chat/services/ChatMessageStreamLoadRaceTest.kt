@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.chat.data.MessageUiModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi

/**
 * Regression coverage for #1135 — a DriveSync/WS write that commits *between*
 * the start of `loadConversation`'s fetch and `setInitialWindow`.
 *
 * The fetch reads a pre-write SQLite snapshot, and both reconcilers
 * (`refreshCachedWindows` on `DriveEvent.Stopped`, `processIncrementalBatch` on
 * `DataEvent.BatchReceived`) skip a conversation that has no window yet — so the
 * message was dropped by all three paths and the stale window was cached and
 * reused on every subsequent open.
 *
 * The race is made deterministic with [GatedSqlDriver]: it lets the paging
 * SELECT run, then parks the reader thread *after* the snapshot has been taken.
 * The test writes the racing row and fires the sync event while the reader is
 * parked, then releases it.
 */
class ChatMessageStreamLoadRaceTest {

    private val chatDriveId = ChatMessageStreamTestFixture.chatDriveId
    private val conversationId = ChatMessageStreamTestFixture.conversationId
    private lateinit var gate: GatedSqlDriver

    private suspend fun buildFixture(scope: TestScope) =
        ChatMessageStreamTestFixture.build(scope) { GatedSqlDriver(it).also { gate = it } }

    // Connection warm-up (sqlite_master, PRAGMAs), #887's pinned-bar refresh (a
    // DriveLocalTagIndex read), and background service reads all pass through the
    // gate on the same 4-wide read pool as the message-page fetch. An unqualified
    // armNextRead() matches whichever of them the pool happens to run first, so the
    // gate can park on the wrong query and mis-sequence the choreography — it passes
    // locally but hangs on CI (runTest timeout). This index hint is emitted only by
    // the per-conversation message-paging SELECT (groupId filter + userDate sort),
    // so it parks on that read alone.
    private val messagePageRead: (String) -> Boolean = { it.contains("idx_chatmessage_convid_userDate") }

    @Test
    fun loadConversation_rowCommittedMidFetch_isRecoveredViaDriveSyncStopped() = runTest {
        val fixture = buildFixture(this)
        val alreadySynced = fixture.seedMessage(userDateMs = 1_000L)
        val racingMessage = fixture.buildMessageFile(userDateMs = 2_000L)

        val fetchA = gate.armNextRead(messagePageRead)
        val load = launch { fixture.stream.loadConversation(conversationId) }
        advanceUntilIdle()

        // Reader is now parked holding the pre-write snapshot.
        fetchA.reached.await()
        fixture.commit(racingMessage)
        fixture.syncEnds()

        fetchA.release()
        load.join()

        val racingId = racingMessage.uniqueId()
        assertTrue(
            fixture.stream.isMessageInWindow(conversationId, alreadySynced),
            "the pre-existing message must still be in the window",
        )
        assertTrue(
            fixture.stream.isMessageInWindow(conversationId, racingId),
            "a row committed while loadConversation was mid-fetch must end up in the window — " +
                "the fetch's snapshot predates it and both reconcilers skip a windowless conversation",
        )
        fixture.close()
    }

    @Test
    fun loadConversation_rowCommittedMidFetch_isRecoveredViaBatchReceived() = runTest {
        val fixture = buildFixture(this)
        fixture.seedMessage(userDateMs = 1_000L)
        val racingMessage = fixture.buildMessageFile(userDateMs = 2_000L)

        // processIncrementalBatch maps on Dispatchers.Default before reaching its
        // window gate, so "the event was emitted" is not "the gate was evaluated".
        // The batch's messages surface right after that gate.
        val batchPastWindowGate = CompletableDeferred<Unit>()
        fixture.onSurfaced = { messages ->
            if (messages.any { it.id == racingMessage.uniqueId() }) batchPastWindowGate.complete(Unit)
        }

        val fetchA = gate.armNextRead(messagePageRead)
        val load = launch { fixture.stream.loadConversation(conversationId) }
        advanceUntilIdle()

        fetchA.reached.await()
        fixture.commit(racingMessage)
        fixture.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = chatDriveId,
                batchData = listOf(racingMessage),
            )
        )
        batchPastWindowGate.await()

        fetchA.release()
        load.join()

        assertTrue(
            fixture.stream.isMessageInWindow(
                conversationId,
                racingMessage.uniqueId(),
            ),
            "a WS-pushed batch for a conversation whose initial load is mid-fetch must not be dropped",
        )
        fixture.close()
    }

    @Test
    fun loadConversation_rowCommittedDuringTheReRead_survivesTheWriteBack() = runTest {
        // The re-read has its own snapshot boundary. By then the window exists, so a
        // batch landing mid-re-read IS upserted into it by processIncrementalBatch —
        // but the re-read's own write-back would replace that window with a page that
        // predates the upsert. Same permanent loss as #1135, one fetch later, and with
        // no reconciler left to heal it until the next DriveEvent.Stopped.
        val fixture = buildFixture(this)
        fixture.seedMessage(userDateMs = 1_000L)
        val duringFetchA = fixture.buildMessageFile(userDateMs = 2_000L)
        val duringReRead = fixture.buildMessageFile(userDateMs = 3_000L)

        val batchPastWindowGate = CompletableDeferred<Unit>()
        fixture.onSurfaced = { messages ->
            if (messages.any { it.id == duringReRead.uniqueId() }) batchPastWindowGate.complete(Unit)
        }

        val fetchA = gate.armNextRead(messagePageRead)
        val load = launch { fixture.stream.loadConversation(conversationId) }
        advanceUntilIdle()

        // Commit during the initial fetch — this is what triggers the re-read.
        fetchA.reached.await()
        fixture.commit(duringFetchA)
        fixture.syncEnds()

        // Arm the re-read's query before letting the initial fetch finish.
        val reRead = gate.armNextRead(messagePageRead)
        fetchA.release()
        reRead.reached.await()

        // Commit during the re-read. The window exists now, so the WS path upserts it.
        fixture.commit(duringReRead)
        fixture.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = chatDriveId,
                batchData = listOf(duringReRead),
            )
        )
        batchPastWindowGate.await()

        reRead.release()
        load.join()

        assertTrue(
            fixture.stream.isMessageInWindow(
                conversationId,
                duringFetchA.uniqueId(),
            ),
            "the re-read must still deliver the row that triggered it",
        )
        assertTrue(
            fixture.stream.isMessageInWindow(
                conversationId,
                duringReRead.uniqueId(),
            ),
            "a row upserted into the window while the re-read was in flight must survive " +
                "its write-back — the re-read merges, it does not replace",
        )
        fixture.close()
    }

    @Test
    fun loadConversationAroundMessage_rowCommittedMidFetch_isRecovered() = runTest {
        // The scroll-anchored open — the common cold-open path — builds its window
        // with the same read-then-register shape and must be equally immune.
        val fixture = buildFixture(this)
        val anchor = fixture.seedMessage(userDateMs = 1_000L)
        val racingMessage = fixture.buildMessageFile(userDateMs = 2_000L)

        // loadAround issues anchor-lookup → older half (DESC) → newer half (ASC).
        // Park on the newer half: it is the last read, and the racing row sorts
        // into it, so the pre-park snapshot provably excludes it.
        val fetchA = gate.armNextRead { messagePageRead(it) && it.contains("ASC") }
        val load = launch { fixture.stream.loadConversationAroundMessage(conversationId, anchor) }
        advanceUntilIdle()

        fetchA.reached.await()
        fixture.commit(racingMessage)
        fixture.syncEnds()

        fetchA.release()
        load.join()

        assertTrue(
            fixture.stream.isMessageInWindow(
                conversationId,
                racingMessage.uniqueId(),
            ),
            "a row committed while loadAround was mid-fetch must end up in the window",
        )
        fixture.close()
    }

    /** What is left to see of a chat of a hundred messages that is cleared while [load] reads it. */
    private suspend fun TestScope.clearedDuring(
        isLive: Boolean,
        open: suspend (ChatMessageStream) -> Unit = {},
        read: (String) -> Boolean = messagePageRead,
        load: suspend (ChatMessageStream, List<HomebaseFile>) -> Unit,
    ): List<MessageUiModel> {
        val fixture = buildFixture(this)
        val files = List(100) { fixture.buildMessageFile(userDateMs = (it + 1) * 1_000L) }
        files.forEach { fixture.commit(it) }
        open(fixture.stream)
        val deleted = files.map { fixture.deleted(it) }
        val stop = gate.armNextRead(read)
        val loading = launch { load(fixture.stream, files) }
        advanceUntilIdle()
        stop.reached.await()
        deleted.forEach { fixture.commit(it) }
        if (isLive) {
            val surfaced = CompletableDeferred<Unit>()
            fixture.onSurfaced = { if (it.size == deleted.size) surfaced.complete(Unit) }
            fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(chatDriveId, deleted))
            surfaced.await()
        } else {
            fixture.syncEnds(brought = deleted.size)
        }
        stop.release()
        loading.join()
        return checkNotNull(fixture.stream.window(conversationId)).shown(fixture.stream.startsAt(conversationId).first()).also { fixture.close() }
    }

    @Test
    fun aChatClearedWhileItOpensShowsNothing() = listOf(true, false).forEach { isLive ->
        runTest {
            assertEquals(emptyList(), clearedDuring(isLive) { stream, _ -> stream.loadConversation(conversationId) }.map { it.content }.distinct())
        }
    }

    @Test
    fun aChatClearedWhileItOpensWhereItWasLeftShowsNothing() = listOf(true, false).forEach { isLive ->
        runTest {
            val left = clearedDuring(isLive, read = { messagePageRead(it) && it.contains("ASC") }) { stream, files ->
                stream.loadConversationAroundMessage(conversationId, files[50].uniqueId())
            }
            assertEquals(emptyList(), left.map { it.content }.distinct())
        }
    }

    @Test
    fun aChatClearedWhileScrollingUpShowsNothing() = listOf(true, false).forEach { isLive ->
        runTest {
            val left = clearedDuring(isLive, open = { it.loadConversation(conversationId) }) { stream, _ -> stream.loadOlderMessages(conversationId) }
            assertEquals(emptyList(), left.map { it.content }.distinct())
        }
    }

    @Test
    fun aPageReadWhileAnotherWindowTookItsPlaceDoesntJoinThat() = runTest {
        val fixture = buildFixture(this)
        val ids = List(300) { fixture.seedMessage(userDateMs = (it + 1) * 1_000L) }
        val page = PaginatedConversationState.PAGE_SIZE
        val stream = fixture.stream
        fun window() = checkNotNull(stream.window(conversationId))
        suspend fun whileReading(direction: String, load: suspend () -> Unit, jump: suspend () -> Unit) {
            val read = gate.armNextRead { messagePageRead(it) && it.contains(direction) }
            val loading = launch { load() }
            advanceUntilIdle()
            read.reached.await()
            jump()
            read.release()
            loading.join()
        }

        stream.loadConversation(conversationId)
        whileReading("DESC", { stream.loadOlderMessages(conversationId) }) { stream.loadConversationAroundMessage(conversationId, ids[50]) }
        assertEquals(ids.subList(50 - page / 2, 51 + page / 2), window().messages.map { it.id })
        assertFalse(window().isLoadingOlder)

        whileReading("ASC", { stream.loadNewerMessages(conversationId) }) { stream.loadConversation(conversationId) }
        assertEquals(ids.takeLast(page), window().messages.map { it.id })
        assertFalse(window().isLoadingNewer)
        fixture.close()
    }
}

/**
 * `SqlDriver` decorator that parks the reader thread immediately AFTER an armed
 * `executeQuery` has run — the query's result set is already materialised, so the
 * caller provably holds a pre-park snapshot of the database while the test mutates
 * it from another thread.
 *
 * One stop is armed at a time; a test that needs to park twice (initial fetch and
 * re-read) arms the second before releasing the first.
 *
 * Blocking here is intentional and safe: reads run on `DatabaseManager`'s IO
 * read dispatcher, never on the test scheduler.
 */
private class GatedSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {

    class ReadStop internal constructor(internal val matches: (String) -> Boolean) {
        internal val gate = CountDownLatch(1)

        /** Completes once the parked query has produced its snapshot. */
        val reached = CompletableDeferred<Unit>()

        fun release() = gate.countDown()
    }

    private val armed = AtomicReference<ReadStop?>(null)

    /**
     * Park on the next query whose SQL satisfies [matching]. There is deliberately
     * no match-all default: connection warm-up (sqlite_master, PRAGMAs), the pinned
     * bar's DriveLocalTagIndex read, and background service reads all pass through
     * this gate on the same read pool, so a caller must name the query it means to
     * park on or it will race them.
     */
    fun armNextRead(matching: (String) -> Boolean): ReadStop =
        ReadStop(matching).also { armed.set(it) }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        val candidate = armed.get()
        val stop = candidate
            ?.takeIf { it.matches(sql) && armed.compareAndSet(it, null) }
        val result = delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        if (stop != null) {
            stop.reached.complete(Unit)
            stop.gate.await()
        }
        return result
    }
}
