package id.homebase.api.sync.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** The backup status refreshes about once a second during a run: on a large ledger it must read an index, not the rows. */
class DeviceBackupStatusQueryTest {
    private val driver: SqlDriver = createInMemoryDatabase().also { OdinDatabase.Schema.create(it) }

    @AfterTest
    fun close() = driver.close()

    private fun fill(rows: Int) {
        driver.execute(null, "BEGIN", 0)
        repeat(rows) { i ->
            driver.execute(null, "INSERT INTO DeviceBackupAsset(deviceAssetId, albumIds, mediaType, createdAt, modifiedAt, size, contentHash, uniqueId, state, attempts, lastError, nextAttemptAt) " +
                "VALUES ('asset-$i', 'album-${i % 7}', ${i % 10 / 9}, $i, $i, ${if (i % 50 == 0) 0 else 4000 + i % 900}, 'hash-$i', 'unique-$i', ${i % 6}, 0, NULL, 0)", 0)
        }
        driver.execute(null, "COMMIT", 0)
    }

    private fun plan(sql: String): String = driver.executeQuery(null, "EXPLAIN QUERY PLAN $sql", { cursor ->
        val lines = mutableListOf<String>()
        while (cursor.next().value) lines += cursor.getString(3).orEmpty()
        QueryResult.Value(lines.joinToString(" | "))
    }, 0).value

    private fun rows(sql: String): List<List<Long>> = driver.executeQuery(null, sql, { cursor ->
        val out = mutableListOf<List<Long>>()
        while (cursor.next().value) out += (0 until 4).mapNotNull { runCatching { cursor.getLong(it) }.getOrNull() }
        QueryResult.Value(out)
    }, 0).value

    @Test
    fun theStatusIsReadFromTheCoveringIndexAlone() {
        fill(1_000)
        val plan = plan(STATUS)
        assertTrue("COVERING INDEX idx_device_backup_state_size" in plan, plan)
    }

    @Test
    fun theOneQueryGivesWhatTheThreeDid() {
        fill(1_000)
        val byState = DeviceBackupAssetQueries(driver).statusByState().executeAsList()
            .associate { it.state to listOf(it.assets, it.bytes, it.unknownSizes) }
        val counts = rows(OLD_COUNTS).associate { it[0] to it[1] }
        val bytes = rows(OLD_BYTES).associate { it[0] to it[1] }
        val unknown = rows(OLD_UNKNOWN).associate { it[0] to it[1] }
        for ((state, values) in byState) {
            assertEquals(counts[state], values[0], "count, state $state")
            assertEquals(bytes[state], values[1], "bytes, state $state")
            assertEquals(unknown[state] ?: 0, values[2], "unknown sizes, state $state")
        }
        assertEquals(counts.keys, byState.keys)
    }

    /** Prints the timings for PHOTOS_OPTIMIZE.md; JVM numbers, so only the ratio carries over to a phone. */
    @Test
    fun fortyThousandRowsTimedTheOldWayAndTheNew() {
        fill(40_000)
        fun median(block: () -> Unit) = List(15) { measureTime(block) }.sorted()[7]
        val new = median { rows(STATUS) }
        driver.execute(null, "DROP INDEX idx_device_backup_state_size", 0)
        val old = median { rows(OLD_COUNTS); rows(OLD_BYTES); rows(OLD_UNKNOWN) }
        println("DeviceBackupStatusQuery 40000 rows, median of 15: old three queries $old, statusByState with index $new")
        assertTrue(new < old, "new $new vs old $old")
    }

    private companion object {
        // statusByState's SQL, for its plan and timing; theOneQueryGivesWhatTheThreeDid runs the generated query.
        const val STATUS = "SELECT state, COUNT(*) AS assets, CAST(COALESCE(SUM(size), 0) AS INTEGER) AS bytes, " +
            "CAST(COALESCE(SUM(size = 0), 0) AS INTEGER) AS unknownSizes FROM DeviceBackupAsset GROUP BY state"
        const val OLD_COUNTS = "SELECT state, COUNT(*) FROM DeviceBackupAsset GROUP BY state"
        const val OLD_BYTES = "SELECT state, CAST(COALESCE(SUM(size), 0) AS INTEGER) AS bytes FROM DeviceBackupAsset GROUP BY state"
        const val OLD_UNKNOWN = "SELECT state, COUNT(*) FROM DeviceBackupAsset WHERE size = 0 GROUP BY state"
    }
}
