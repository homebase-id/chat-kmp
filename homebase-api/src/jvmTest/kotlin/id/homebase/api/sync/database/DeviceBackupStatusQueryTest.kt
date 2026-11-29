package id.homebase.api.sync.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** The backup status refreshes about once a second during a run: on a large ledger it must read an index, not the rows. */
class DeviceBackupStatusQueryTest {
    private val driver = SqlCapture(createInMemoryDatabase())
    private val queries = DeviceBackupAssetQueries(driver)

    @AfterTest
    fun close() = driver.close()

    private fun fill(rows: Int) = queries.transaction {
        repeat(rows) { i ->
            val size = if (i % 50 == 0) 0L else 4000L + i % 900
            queries.insertOrIgnore("asset-$i", "album-${i % 7}", (i % 10 / 9).toLong(), i.toLong(), i.toLong(), size, (i % 6).toLong())
        }
    }

    private fun status() = queries.statusByState().executeAsList()

    private fun plan(sql: String): String = driver.executeQuery(null, "EXPLAIN QUERY PLAN $sql", { cursor ->
        val lines = mutableListOf<String>()
        while (cursor.next().value) lines += cursor.getString(3).orEmpty()
        QueryResult.Value(lines.joinToString(" | "))
    }, 0).value

    private fun byState(sql: String): Map<Long, Long> = driver.executeQuery(null, sql, { cursor ->
        val out = mutableMapOf<Long, Long>()
        while (cursor.next().value) out[cursor.getLong(0)!!] = cursor.getLong(1)!!
        QueryResult.Value(out)
    }, 0).value

    @Test
    fun theStatusIsReadFromTheCoveringIndexAlone() {
        fill(1_000)
        status()
        val plan = plan(driver.lastQuery!!)
        assertTrue("COVERING INDEX idx_device_backup_state_size" in plan, plan)
    }

    @Test
    fun theOneQueryGivesWhatTheThreeDid() {
        fill(1_000)
        val totals = status().associateBy { it.state }
        val counts = byState(OLD_COUNTS)
        val bytes = byState(OLD_BYTES)
        val unknown = byState(OLD_UNKNOWN)
        assertEquals(counts.keys, totals.keys)
        for ((state, row) in totals) {
            assertEquals(counts[state], row.assets, "count, state $state")
            assertEquals(bytes[state], row.bytes, "bytes, state $state")
            assertEquals(unknown[state] ?: 0, row.unknownSizes, "unknown sizes, state $state")
        }
    }

    /** Prints the timings for PHOTOS_OPTIMIZE.md; JVM numbers, so only the ratio carries over to a phone. */
    @Test
    fun fortyThousandRowsTimedTheOldWayAndTheNew() {
        fill(40_000)
        fun median(block: () -> Unit) = List(15) { measureTime(block) }.sorted()[7]
        val new = median { status() }
        driver.execute(null, "DROP INDEX idx_device_backup_state_size", 0)
        val old = median { byState(OLD_COUNTS); byState(OLD_BYTES); byState(OLD_UNKNOWN) }
        println("DeviceBackupStatusQuery 40000 rows, median of 15: old three queries $old, statusByState with index $new")
        assertTrue(new < old, "new $new vs old $old")
    }

    private companion object {
        const val OLD_COUNTS = "SELECT state, COUNT(*) FROM DeviceBackupAsset GROUP BY state"
        const val OLD_BYTES = "SELECT state, CAST(COALESCE(SUM(size), 0) AS INTEGER) FROM DeviceBackupAsset GROUP BY state"
        const val OLD_UNKNOWN = "SELECT state, COUNT(*) FROM DeviceBackupAsset WHERE size = 0 GROUP BY state"
    }
}

/** Keeps the SQL of the last generated query, so its plan is read from the real statement. */
private class SqlCapture(private val driver: SqlDriver) : SqlDriver by driver {
    var lastQuery: String? = null
        private set

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        if (identifier != null) lastQuery = sql
        return driver.executeQuery(identifier, sql, mapper, parameters, binders)
    }
}
