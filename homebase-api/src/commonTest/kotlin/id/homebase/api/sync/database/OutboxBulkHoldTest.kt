package id.homebase.api.sync.database

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** A bulk hold that never answers, or a worker cancelled inside it, must not keep the worker's send permit. */
class OutboxBulkHoldTest {

    private fun run(body: suspend TestScope.(DatabaseManager, OutboxSync, TestUploader, EventBus, CoroutineScope) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = DatabaseManager({ createInMemoryDatabase() }, dispatcher = dispatcher, readDispatcher = dispatcher)
        try {
            val uploader = TestUploader()
            val bus = EventBus()
            val workers = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))
            val sync = OutboxSync(db, uploader, bus, workers)
            sync.setOnline(true)
            body(db, sync, uploader, bus, workers)
        } finally {
            db.close()
        }
    }

    private suspend fun DatabaseManager.enqueue(priority: Long): Uuid {
        val id = Uuid.random()
        outbox.insert(
            driveId = Uuid.random(),
            uniqueId = id,
            dependencyUniqueId = null,
            priority = priority,
            uploadType = 0,
            json = byteArrayOf(),
            filePaths = null,
        )
        return id
    }

    @Test
    fun aWorkerCancelledDuringTheHoldGivesBackItsPermit() = run { db, sync, uploader, bus, workers ->
        sync.holdBulkSends = { awaitCancellation() }
        repeat(3) {
            assertTrue(sync.send(), "send ${it + 1} got a permit")
            runCurrent()
            workers.coroutineContext.job.cancelChildren()
            advanceTimeBy(60_000)
            runCurrent()
            assertIs<BackendEvent.OutboxEvent.Completed>(bus.events.replayCache.last(), "the worker count went back to zero")
        }

        sync.holdBulkSends = { false }
        val message = db.enqueue(priority = 1)
        assertTrue(sync.send(), "a send after three cancelled workers still gets a permit")
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(message), uploader.uploaded.map { it.uniqueId })
    }

    @Test
    fun aHoldThatNeverAnswersDoesNotStallTheOutbox() = run { db, sync, uploader, bus, _ ->
        sync.holdBulkSends = { awaitCancellation() }
        val bulk = db.enqueue(OUTBOX_BULK_PRIORITY)

        assertTrue(sync.send())
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf(bulk), uploader.uploaded.map { it.uniqueId })
        assertIs<BackendEvent.OutboxEvent.Completed>(bus.events.replayCache.last())
        repeat(3) { assertTrue(sync.send(), "send ${it + 1} after the stalled hold got a permit") }
    }
}
