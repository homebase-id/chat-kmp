package id.homebase.api.sync.database

import id.homebase.api.client.drives.upload.UpdateLocalAppdataContentOutboxRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

/** Rows that wait for each other would never go out: the newest one's order wins. */
class OutboxLoopTest {
    private val drive = Uuid.random()
    private val file = Uuid.random()
    private val message = Uuid.random()
    private val other = Uuid.random()

    private suspend fun DatabaseManager.queue(uniqueId: Uuid, after: Uuid? = null) =
        outbox.insert(drive, uniqueId, after, priority = 1, uploadType = 0, json = byteArrayOf(), filePaths = null)

    /** As a version without the guard left it. */
    private suspend fun DatabaseManager.queueUnguarded(uniqueId: Uuid, after: Uuid?) =
        withWriteValue { it.outboxQueries.insert(drive, uniqueId, after, 1, 0, 0, 0, null, 0, byteArrayOf(), null) }

    private suspend fun DatabaseManager.waitsFor(uniqueId: Uuid) = outbox.selectByDriveAndUnique(drive, uniqueId)!!.dependencyUniqueId

    private suspend fun DatabaseManager.sent(): List<Uuid> = buildList {
        while (true) {
            val row = outbox.checkout() ?: break
            add(row.uniqueId)
            outbox.deleteByRowId(row.rowId)
        }
        assertEquals(0, outbox.count())
    }

    @Test
    fun aRowQueuedBehindOneThatWaitsForIt_goesAfterIt() = runOutboxSyncTest { db, _ ->
        db.queue(message, after = file)
        db.queue(file, after = message)

        assertEquals(listOf(message, file), db.sent())
    }

    @Test
    fun aLoopThroughMoreRows_opensAtTheRowThatWaitedForTheNewOne() = runOutboxSyncTest { db, _ ->
        db.queue(message, after = file)
        db.queue(other, after = message)
        db.queue(file, after = other)

        assertEquals(listOf(message, other, file), db.sent())
    }

    @Test
    fun aRowWaitingForItself_waitsForNothing() = runOutboxSyncTest { db, _ ->
        db.queue(file, after = file)

        assertNull(db.waitsFor(file))
    }

    @Test
    fun rowsOutsideALoop_keepWaiting() = runOutboxSyncTest { db, _ ->
        db.queue(message, after = file)
        db.queue(other, after = file)
        db.queue(file, after = message)

        assertEquals(file, db.waitsFor(other))
        assertEquals(message, db.waitsFor(file))
    }

    @Test
    fun aNewerLocalAppDataWrite_afterTheOlderOneFailed_goesLast() = runOutboxSyncTest { db, sync ->
        val keyB = OutboxSync.localAppDataFollowUpKey(file)
        suspend fun write(content: String) =
            sync.enqueueLatest(UpdateLocalAppdataContentOutboxRequest(driveId = drive, fileId = file, versionTag = null, content = content), sendNow = false)
        write("1")
        val first = db.outbox.checkout()!!
        write("2")
        db.outbox.deleteByRowId(first.rowId)
        val second = db.outbox.checkout()!!
        write("3")
        db.outbox.checkInFailed(checkOutStamp = second.checkOutStamp!!, nextRunTime = 0)

        assertEquals(listOf(keyB, file), db.sent())
    }

    @Test
    fun rowsAlreadyInALoop_goOutOnceFreed_inTheNewestOnesOrder() = runOutboxSyncTest { db, _ ->
        db.queueUnguarded(message, after = file)
        db.queueUnguarded(file, after = message)
        db.queueUnguarded(other, after = message)
        assertNull(db.outbox.checkout())

        assertEquals(1, db.outbox.openLoops())

        assertEquals(message, db.waitsFor(file))
        assertEquals(message, db.waitsFor(other))
        assertEquals(message, db.sent().first())
    }

    @Test
    fun aChainWithoutALoop_isLeftAlone() = runOutboxSyncTest { db, _ ->
        db.queue(file)
        db.queue(message, after = file)
        db.queue(other, after = message)

        assertEquals(0, db.outbox.openLoops())
        assertEquals(listOf(file, message, other), db.sent())
    }
}
