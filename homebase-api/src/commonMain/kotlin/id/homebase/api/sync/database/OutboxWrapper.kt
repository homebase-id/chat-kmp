package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver
import id.homebase.api.common.time.UnixTimeUtc
import kotlin.Long
import kotlin.uuid.Uuid
import kotlinx.atomicfu.atomic

class OutboxWrapper(
    driver: SqlDriver,
    outboxAdapter: Outbox.Adapter,
    private val databaseManager: DatabaseManager
) {
    private val delegate = OutboxQueries(driver, outboxAdapter)

    private val lastId = atomic(0L)

    // TEMP HACK - will make a different design
    fun getUniqueId(): Long {
        while (true) {
            val now = UnixTimeUtc.now().milliseconds
            val current = lastId.value
            val candidate = if (now > current) now else current + 1
            if (lastId.compareAndSet(current, candidate)) {
                return candidate
            }
        }
    }

    suspend fun checkout(belowPriority: Long = Long.MAX_VALUE): Outbox? {
        return databaseManager.withWriteValue {
            delegate.checkout(getUniqueId(), UnixTimeUtc.now().milliseconds, belowPriority).executeAsOneOrNull()
        }
    }

    suspend fun nextScheduled(belowPriority: Long = Long.MAX_VALUE): UnixTimeUtc? {
        val n = databaseManager.readValue("outbox.nextScheduled") {
            delegate.nextScheduled(belowPriority).executeAsOneOrNull()
        }
        return if (n == null) null else UnixTimeUtc(n)
    }

    suspend fun selectCheckedOut(checkOutStamp: Long): Outbox? =
        databaseManager.readValue("outbox.selectCheckedOut") {
            delegate.selectCheckedOut(checkOutStamp).executeAsOneOrNull()
        }

    /** The single pending row for (driveId, uniqueId), or null if nothing is
     *  queued. Outbox is UNIQUE(driveId, uniqueId), so there is at most one. */
    suspend fun selectByDriveAndUnique(driveId: Uuid, uniqueId: Uuid): Outbox? =
        databaseManager.readValue("outbox.selectByDriveAndUnique") {
            delegate.selectByDriveAndUnique(driveId, uniqueId).executeAsOneOrNull()
        }

    /** Rows of [uploadType] for [driveId] that no worker holds and none has tried yet (an offline retry counts no attempt but moves nextRunTime). */
    suspend fun selectUntriedByDriveAndType(driveId: Uuid, uploadType: Long): List<Outbox> =
        databaseManager.readValue("outbox.selectUntriedByDriveAndType") {
            delegate.selectUntriedByDriveAndType(driveId, uploadType).executeAsList()
        }

    suspend fun selectByDriveAndType(driveId: Uuid, uploadType: Long): List<Outbox> =
        databaseManager.readValue("outbox.selectByDriveAndType") {
            delegate.selectByDriveAndType(driveId, uploadType).executeAsList()
        }

    /** True when any outbox row still exists for [uniqueId] (across drives) —
     *  i.e. a dependency a queued message is waiting on hasn't drained yet. */
    suspend fun existsByUniqueId(uniqueId: Uuid): Boolean =
        databaseManager.readValue("outbox.existsByUniqueId") {
            delegate.existsByUniqueId(uniqueId).executeAsOne() > 0L
        }

    /** The row for [uniqueId] across drives (or null) — used to walk a
     *  dependency chain from a message to the earlier one it's blocked on. */
    suspend fun selectByUniqueId(uniqueId: Uuid): Outbox? =
        databaseManager.readValue("outbox.selectByUniqueId") {
            delegate.selectByUniqueId(uniqueId).executeAsOneOrNull()
        }

    suspend fun existsBulkByDrive(driveId: Uuid): Boolean =
        databaseManager.readValue("outbox.existsBulkByDrive") { delegate.existsByDriveFromPriority(driveId, OUTBOX_BULK_PRIORITY).executeAsOne() }

    suspend fun count(): Long =
        databaseManager.readValue("outbox.count") { delegate.count().executeAsOne() }

    /** Two rows waiting for each other would never go out: one that would close a loop wins, and the row waiting for it stops waiting. */
    suspend fun insert(
        driveId: Uuid,
        uniqueId: Uuid, //rename to uniqueId; be sure to update the c (and select by uniqueid)
        dependencyUniqueId: Uuid?,  // if i type 3 messages, ensure each one is depending on the previous message; same for reactions and conversations; use the uniqueId
        priority: Long,
        uploadType: Long,
        json: ByteArray,
        filePaths: ByteArray?,
    ): Long {
        return databaseManager.withWriteValue {
            delegate.transactionWithResult {
                val inserted = delegate.insert(
                    driveId,
                    uniqueId,
                    dependencyUniqueId,
                    priority,
                    0,
                    0,
                    0,
                    null,
                    uploadType,
                    json,
                    filePaths
                ).value
                if (dependencyUniqueId != null) delegate.openLoopThrough(uniqueId)
                inserted
            }
        }
    }

    suspend fun openLoops(): Long = databaseManager.withWriteValue {
        delegate.transactionWithResult {
            delegate.selectWaitingForAWaitingRow().executeAsList().sumOf { delegate.openLoopThrough(it).value }
        }
    }

    /** Points rows of [uploadNewFile] queued behind [heldUniqueId] at [newDependency]. Other rows on it (an edit,
     *  a reaction) keep waiting for it. */
    suspend fun repointNewFilesQueuedBehind(heldUniqueId: Uuid, newDependency: Uuid?, uploadNewFile: Long): Long =
        databaseManager.withWriteValue {
            delegate.transactionWithResult {
                val moved = delegate.repointNewFilesQueuedBehind(newDependency, heldUniqueId, uploadNewFile).value
                if (newDependency != null) delegate.openLoopThrough(newDependency)
                moved
            }
        }

    suspend fun checkInFailed(
        checkOutStamp: Long,
        nextRunTime: Long,
    ): Long {
        // Named args are load-bearing: the generated query's parameter order is
        // (nextRunTime, checkOutStamp) — SQL appearance order, both Long. The
        // original positional call had them SWAPPED, so the WHERE never matched:
        // failed rows stayed checked out (zombies) until the next app start's
        // clearCheckedOut, and in-session retry/backoff never actually ran.
        return databaseManager.withWriteValue {
            delegate.checkInFailed(nextRunTime = nextRunTime, checkOutStamp = checkOutStamp).value
        }
    }

    /** Check a row back in WITHOUT incrementing checkOutCount (#987): used for
     *  connectivity-class failures so hopeless offline probes never burn the
     *  MAX_RETRIES drop budget. Same named-args caution as [checkInFailed]. */
    suspend fun checkInUncharged(
        checkOutStamp: Long,
        nextRunTime: Long,
    ): Long {
        return databaseManager.withWriteValue {
            delegate.checkInUncharged(nextRunTime = nextRunTime, checkOutStamp = checkOutStamp).value
        }
    }

    /** Reset a queued row's next-attempt time (ms epoch). Returns the number of
     *  rows changed: 0 when the row is missing or currently checked out — an
     *  in-flight row's nextRunTime is owned by [checkInFailed]. */
    suspend fun setNextRunTime(
        driveId: Uuid,
        uniqueId: Uuid,
        nextRunTime: Long,
    ): Long {
        return databaseManager.withWriteValue {
            delegate.setNextRunTime(nextRunTime = nextRunTime, driveId = driveId, uniqueId = uniqueId).value
        }
    }


    suspend fun clearCheckedOut(): Long
    {
        return databaseManager.withWriteValue {
            delegate.clearCheckedOut().value
        }
    }

    suspend fun deleteByRowId(
        rowId: Long,
    ): Long
    {
        return databaseManager.withWriteValue {
            delegate.deleteByRowId(rowId).value
        }
    }

    suspend fun deleteBy(
        driveId: Uuid,
        uniqueId: Uuid,
    ): Long {
        return databaseManager.withWriteValue {
            delegate.deleteBy(driveId, uniqueId).value
        }
    }

    /** Deletes the row only when no worker holds it; returns rows deleted, 0 when it's gone or in flight. */
    suspend fun deleteByIfNotCheckedOut(
        driveId: Uuid,
        uniqueId: Uuid,
    ): Long {
        return databaseManager.withWriteValue {
            delegate.deleteByIfNotCheckedOut(driveId, uniqueId).value
        }
    }

    /**
     * The row for (driveId, uniqueId), deleted when no worker holds it, as one write saw it; null when there's none.
     * One write, so no checkout lands between the look and the delete.
     */
    suspend fun removeIdle(driveId: Uuid, uniqueId: Uuid): IdleRemoval? = databaseManager.withWriteValue {
        delegate.selectByDriveAndUnique(driveId, uniqueId).executeAsOneOrNull()?.let { row ->
            val idle = row.checkOutStamp == null
            if (idle) delegate.deleteByRowId(row.rowId)
            IdleRemoval(row, deleted = idle)
        }
    }

    suspend fun deleteAll(): Long {
        return databaseManager.withWriteValue { delegate.deleteAll().value }
    }
}

class IdleRemoval(val row: Outbox, val deleted: Boolean)
