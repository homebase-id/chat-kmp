package id.homebase.photobase.gallery

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DayCount
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PhotoDayIndexTest {
    /** A library in a database: day -> photos, read the way the real queries read it. */
    private class Library {
        val days = mutableMapOf(20 to 3, 18 to 1, 15 to 7)
        var builds = 0
        var failDayOf = false
        var failRebuild = false
        // As a zone an odd number of minutes from UTC.
        var offsetMs = 0L
        val recounted = mutableListOf<Int>()
        var countedFor = "frodo UTC"
        var signedOut = false

        fun index(scope: TestScope, changes: MutableSharedFlow<PhotoChange>, recheckEvery: Duration? = null, placedBy: PhotoTime = PhotoTime.Taken) = PhotoDayIndex(
            dayCounts = { check(!failRebuild) { "database closed" }; builds++; days.entries.sortedByDescending { it.key }.map { DayCount(it.key, it.value) } },
            dayOf = { userDate ->
                check(!failDayOf) { "database closed" }
                if (userDate == NO_DAY) null else ((userDate + offsetMs).floorDiv(DAY_MS)).toInt()
            },
            photosOn = { day ->
                recounted += day
                days[day] ?: 0
            },
            countedFor = { check(!signedOut) { "no active credentials" }; countedFor },
            changes = changes,
            scope = scope.backgroundScope,
            recheckEvery = recheckEvery,
            placedAtMs = placedBy::of,
        )
    }

    private fun arrived(vararg userDates: Long) = PhotoChange.FilesArrived(userDates.map { galleryTestFile(it) })

    private fun TestScope.setUp(): Triple<Library, MutableSharedFlow<PhotoChange>, PhotoDayIndex> {
        val library = Library()
        val changes = MutableSharedFlow<PhotoChange>()
        val index = library.index(this, changes)
        runCurrent()
        return Triple(library, changes, index)
    }

    @Test
    fun itCountsOnFirstLookAndNotAgainWhileNothingChanged() = runTest {
        val (library, _, index) = setUp()
        assertEquals(0, library.builds, "nothing is counted until the gallery wants it")

        val days = index.days.first()
        assertContentEquals(intArrayOf(20, 18, 15), days.days)
        assertContentEquals(intArrayOf(3, 1, 7), days.counts)
        assertEquals(11, days.photos)

        index.days.first()
        assertEquals(1, library.builds)
    }

    @Test
    fun whileNobodyLooksAChangeOnlyMarksItStale() = runTest {
        val (library, changes, index) = setUp()
        index.days.first()

        library.days[21] = 2
        changes.emit(arrived(21 * DAY_MS))
        changes.emit(PhotoChange.RoundFinished)
        runCurrent()
        assertEquals(1, library.builds, "a reconnect or a background sync costs nothing")

        assertContentEquals(intArrayOf(21, 20, 18, 15), index.days.first().days)
        assertEquals(2, library.builds)
    }

    @Test
    fun whileItsShownAnArrivingPhotoRecountsItsDayOnly() = runTest {
        val (library, changes, index) = setUp()
        val shown = mutableListOf<LibraryDays>()
        val watching = launch { index.days.collect { shown += it } }
        runCurrent()

        library.days[19] = 1
        library.days[20] = 4
        library.days.remove(15)
        changes.emit(arrived(19 * DAY_MS + 5, 20 * DAY_MS, 15 * DAY_MS, 20 * DAY_MS))
        runCurrent()

        assertContentEquals(intArrayOf(20, 19, 18), shown.last().days, "a new day goes in its place, an emptied one goes")
        assertContentEquals(intArrayOf(4, 1, 1), shown.last().counts)
        assertEquals(listOf(15, 19, 20), library.recounted.sorted(), "each day counted once, however many photos arrived on it")
        assertEquals(1, library.builds)
        watching.cancel()
    }

    @Test
    fun aGalleryByTimeAddedRecountsTheDayAPhotoWasAddedOnNotTaken() = runTest {
        val library = Library()
        val changes = MutableSharedFlow<PhotoChange>()
        val index = library.index(this, changes, placedBy = PhotoTime.Added)
        val watching = launch { index.days.collect { } }
        runCurrent()

        val oldPhotoAddedOnDay20 = galleryTestFile(15 * DAY_MS).let { it.copy(fileMetadata = it.fileMetadata.copy(created = UnixTimeUtc(20 * DAY_MS + 5))) }
        changes.emit(PhotoChange.FilesArrived(listOf(oldPhotoAddedOnDay20)))
        runCurrent()

        assertEquals(listOf(20), library.recounted)
        watching.cancel()
    }

    @Test
    fun aPhotoTimedByHandCountsEverythingAgain() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        // Moved from day 15 to day 19: the change names only 19.
        library.days[15] = 6
        library.days[19] = 1
        val moved = galleryTestFile(19 * DAY_MS).let {
            it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(content = """{"v":1,"timeSetAtMs":1}""")))
        }
        changes.emit(PhotoChange.FilesArrived(listOf(moved)))
        runCurrent()

        assertEquals(2, library.builds)
        assertEquals(6, index.days.first().countOf(15))
        watching.cancel()
    }

    @Test
    fun whileItsShownAFinishedRoundCountsAgain() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        changes.emit(PhotoChange.RoundFinished)
        runCurrent()
        assertEquals(2, library.builds)
        watching.cancel()
    }

    @Test
    fun aWatchedIndexWhosePhotosLeaveWithTimeCountsAgainOnceItsKeyMovesAndOnlyWhileWatched() = runTest {
        val library = Library()
        val index = library.index(this, MutableSharedFlow(), recheckEvery = 60.seconds)
        val watching = launch { index.days.collect { } }
        val touched = mutableListOf<Map<Int, List<HomebaseFile>>?>()
        val listening = launch { index.touched.collect { touched += it } }
        runCurrent()

        advanceTimeBy(61.seconds)
        assertEquals(1, library.builds, "nothing moved")
        library.countedFor = "frodo UTC since 1"
        advanceTimeBy(60.seconds)
        assertEquals(2, library.builds)
        assertEquals(emptyList<Map<Int, List<HomebaseFile>>?>(), touched, "only time passed and no photo left: nothing to read again")
        library.countedFor = "frodo UTC since 2"
        library.days.remove(18)
        advanceTimeBy(60.seconds)
        assertEquals(3, library.builds)
        assertContentEquals(intArrayOf(20, 15), index.days.first().days)
        assertEquals(listOf<Map<Int, List<HomebaseFile>>?>(null), touched)
        listening.cancel()

        watching.cancel()
        runCurrent()
        library.countedFor = "frodo UTC since 3"
        advanceTimeBy(180.seconds)
        assertEquals(3, library.builds, "not while nobody looks")
    }

    @Test
    fun anotherTimeZoneOrIdentityCountsAgain() = runTest {
        val (library, _, index) = setUp()
        index.days.first()

        library.countedFor = "frodo Europe/Copenhagen"
        index.days.first()
        assertEquals(2, library.builds)
    }

    @Test
    fun aFailedRecountCountsEverythingAgainOnTheNextChangeWhileShown() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        library.failDayOf = true
        changes.emit(arrived(20 * DAY_MS))
        runCurrent()
        library.failDayOf = false
        library.days[21] = 1
        changes.emit(arrived(21 * DAY_MS))
        runCurrent()

        assertEquals(2, library.builds, "the screen mustn't keep stale days for the rest of the visit")
        assertContentEquals(intArrayOf(21, 20, 18, 15), index.days.first().days)
        watching.cancel()
    }

    @Test
    fun aChangeWhileSignedOutDoesntStopItFollowingChanges() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        library.signedOut = true
        changes.emit(PhotoChange.RoundFinished)
        runCurrent()
        library.signedOut = false
        library.days[21] = 1
        changes.emit(PhotoChange.RoundFinished)
        runCurrent()

        assertContentEquals(intArrayOf(21, 20, 18, 15), index.days.first().days)
        watching.cancel()
    }

    @Test
    fun forgettingWhileShownShowsNoDays() = runTest {
        val (_, _, index) = setUp()
        val shown = mutableListOf<LibraryDays>()
        val watching = launch { index.days.collect { shown += it } }
        runCurrent()

        index.forget()
        runCurrent()

        assertEquals(0, shown.last().photos)
        watching.cancel()
    }

    @Test
    fun aNewTimeZoneWhileShownCountsEverythingAgain() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        library.countedFor = "frodo Asia/Tokyo"
        changes.emit(arrived(20 * DAY_MS))
        runCurrent()

        assertEquals(2, library.builds)
        assertEquals(emptyList(), library.recounted, "a day counted in another zone mustn't go in among the old ones")
        watching.cancel()
    }

    @Test
    fun aCatchUpOfManyPhotosCountsTheLibraryOnceInsteadOfDayByDay() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        changes.emit(PhotoChange.FilesArrived(List(201) { galleryTestFile(it * DAY_MS) }))
        runCurrent()

        assertEquals(2, library.builds)
        assertEquals(emptyList(), library.recounted)
        watching.cancel()
    }

    @Test
    fun aPhotoWithNoDayIsLeftOut() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()
        library.days[19] = 1

        changes.emit(arrived(NO_DAY, 19 * DAY_MS))
        runCurrent()

        assertContentEquals(intArrayOf(20, 19, 18, 15), index.days.first().days)
        watching.cancel()
    }

    @Test
    fun forgettingStartsFromScratch() = runTest {
        val (library, _, index) = setUp()
        index.days.first()
        index.forget()
        library.days.clear()

        assertEquals(0, index.days.first().photos)
        assertEquals(2, library.builds)
    }

    @Test
    fun aBackupsBurstOfPhotosCountsTheirDayOncePerGap() = runTest {
        val (library, changes, index) = setUp()
        val watching = launch { index.days.collect { } }
        runCurrent()

        repeat(5) {
            library.days[20] = 4 + it
            changes.emit(arrived(20 * DAY_MS + it))
            runCurrent()
        }
        assertEquals(listOf(20), library.recounted, "the first photo counts at once; the rest wait for the gap")

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(listOf(20, 20), library.recounted)
        assertEquals(8, index.days.first().counts[0])
        watching.cancel()
    }

    @Test
    fun aQuarterHourAcrossAnOddMinuteMidnightRecountsBothDays() = runTest {
        val (library, changes, index) = setUp()
        library.offsetMs = 2_670_000 // 44 min 30 s ahead, as Monrovia was until 1972
        val watching = launch { index.days.collect { } }
        runCurrent()

        val midnight = 20 * DAY_MS - library.offsetMs
        changes.emit(arrived(midnight - 10_000, midnight + 10_000))
        runCurrent()

        assertEquals(setOf(19, 20), library.recounted.toSet())
        watching.cancel()
    }

    @Test
    fun forgettingClearsAFailedCount() = runTest {
        val (library, _, index) = setUp()
        library.failRebuild = true
        index.recount()
        assertTrue(index.failed.value)

        index.forget()
        assertFalse(index.failed.value, "a new library mustn't open on the last one's error")
    }

    @Test
    fun itSaysWhichDaysItTouchedAndThatACountFailed() = runTest {
        val (library, changes, index) = setUp()
        val touched = mutableListOf<Map<Int, List<HomebaseFile>>?>()
        val listening = launch { index.touched.collect { touched += it } }
        val watching = launch { index.days.collect { } }
        runCurrent()

        changes.emit(arrived(18 * DAY_MS, 20 * DAY_MS))
        runCurrent()
        assertEquals(listOf(null, setOf(18, 20)), touched.map { it?.keys }, "the first count touches every day, a recount its own")

        library.failRebuild = true
        index.recount()
        assertTrue(index.failed.value)
        library.failRebuild = false
        index.recount()
        assertFalse(index.failed.value)
        listening.cancel()
        watching.cancel()
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val NO_DAY = Long.MAX_VALUE
    }
}
