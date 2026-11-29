package id.homebase.api.sync.database

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.measureTime
import org.junit.Assume.assumeTrue

/** For PHOTOS_OPTIMIZE.md: the old three status aggregates against statusByState, 40,000 rows. JVM numbers: only the ratio carries over. */
class DeviceBackupStatusQueryBench {
    private val ledger = DeviceBackupStatusQueryTest()

    @AfterTest
    fun close() = ledger.close()

    @Test
    fun fortyThousandRows() {
        assumeTrue("Set DB_BENCH=1 to run the database benchmark", System.getenv("DB_BENCH") == "1")
        ledger.fill(40_000)
        fun median(block: () -> Unit) = List(15) { measureTime(block) }.sorted()[7]
        repeat(3) { ledger.status(); DeviceBackupStatusQueryTest.OLD.forEach(ledger::byState) }
        val new = median { ledger.status() }
        ledger.driver.execute(null, "DROP INDEX idx_device_backup_state_size", 0)
        val old = median { DeviceBackupStatusQueryTest.OLD.forEach(ledger::byState) }
        println("DeviceBackupStatusQuery 40000 rows, median of 15: old three queries $old, statusByState with index $new")
    }
}
