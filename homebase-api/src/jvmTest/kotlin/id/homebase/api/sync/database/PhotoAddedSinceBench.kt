package id.homebase.api.sync.database

import app.cash.sqldelight.db.QueryResult
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.measureTime
import kotlin.uuid.Uuid
import org.junit.Assume.assumeTrue

/**
 * For PHOTOS_OPTIMIZE.md: Recently added's queries on 40,000 library photos with 2,700-character headers, against the
 * shapes not shipped. JVM numbers: only the ratios carry over to a phone.
 */
class PhotoAddedSinceBench {
    private val identity = Uuid.random()
    private val drive = Uuid.random()

    @Test
    fun fortyThousandPhotos() = runBlocking {
        assumeTrue("Set DB_BENCH=1 to run the database benchmark", System.getenv("DB_BENCH") == "1")
        for (added in listOf(500, 10_000)) measure(added)
    }

    private suspend fun measure(addedCount: Int) {
        val db = DatabaseManager({ createInMemoryDatabase() })
        val now = 1_764_000_000_000L
        val day = 86_400_000L
        val since = now - day
        val random = Random(7)
        val header = "x".repeat(2_700)
        val driver = db.driver
        driver.execute(null, "BEGIN", 0)
        repeat(40_000) { i ->
            val recent = i < addedCount
            // Half the new ones taken today, half a drop of old photos.
            val taken = if (recent && i % 2 == 0) now - random.nextLong(day) else now - random.nextLong(3_650 * day)
            val created = if (recent) since + random.nextLong(day) else minOf(taken + random.nextLong(day), since - 1)
            driver.execute(
                null,
                "INSERT INTO DriveMainIndex (identityId, driveId, fileId, fileType, dataType, archivalStatus, fileState, historyStatus, " +
                    "userDate, created, modified, fileSystemType, jsonHeader) VALUES (?, ?, ?, 7201, 0, 0, 1, 0, ?, ?, ?, 0, ?)",
                7,
            ) {
                bindBytes(0, identity.toByteArray())
                bindBytes(1, drive.toByteArray())
                bindBytes(2, Uuid.random().toByteArray())
                bindLong(3, taken)
                bindLong(4, created)
                bindLong(5, created)
                bindString(6, header)
            }
        }
        driver.execute(null, "COMMIT", 0)
        val version = driver.executeQuery(null, "SELECT sqlite_version()", { cursor -> cursor.next(); QueryResult.Value(cursor.getString(0)) }, 0).value
        val added = PhotoFilter.AddedSince(since, 0)
        val library = PhotoFilter.Shelf(0)
        val today = db.photoDays.dayCounts(identity, drive, added).first().day
        val photos = "FROM DriveMainIndex %s WHERE identityId = ? AND driveId = ? AND fileSystemType = 0 AND fileType = 7201 " +
            "AND fileState = 1 AND archivalStatus = 0 AND created >= ?"
        val todayRange = " AND userDate >= ${(today - 1L) * day} AND userDate < ${(today + 2L) * day}"
        fun count(sql: String) = driver.executeQuery(null, "SELECT count(*), sum(length(jsonHeader)) $sql", { QueryResult.Value(it.next().value) }, 3) {
            bindBytes(0, identity.toByteArray())
            bindBytes(1, drive.toByteArray())
            bindLong(2, since)
        }

        suspend fun median(block: suspend () -> Unit): Duration {
            repeat(3) { block() }
            return List(15) { measureTime { block() } }.sorted()[7]
        }
        val results = listOf(
            "library day counts" to median { db.photoDays.dayCounts(identity, drive, library) },
            "day counts (shipped: Idx0's created range)" to median { db.photoDays.dayCounts(identity, drive, added) },
            "day counts through IdxPhotoShelf" to median { count(photos.format("INDEXED BY IdxPhotoShelf")) },
            "today's count (shipped: IdxPhotoShelf's days)" to median { db.photoDays.photosOn(identity, drive, added, today) },
            "today's headers (shipped: IdxPhotoShelf's days)" to median { db.photoDays.headersOnDays(identity, drive, added, today, today) },
            "today's headers, same SQL, through IdxPhotoShelf" to median { count(photos.format("INDEXED BY IdxPhotoShelf") + todayRange) },
            "today's headers, same SQL, through Idx0" to median { count(photos.format("INDEXED BY Idx0DriveMainIndex") + todayRange) },
            "library, today's headers" to median { db.photoDays.headersOnDays(identity, drive, library, today, today) },
        )
        println("PhotoAddedSinceBench, SQLite $version, 40000 photos, $addedCount added, median of 15:")
        for ((name, took) in results) println("  $name: $took")
        db.close()
    }
}
