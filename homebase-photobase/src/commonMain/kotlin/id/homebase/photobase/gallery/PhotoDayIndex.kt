package id.homebase.photobase.gallery

import id.homebase.photobase.parseRecord
import id.homebase.photobase.backup.PhotoContent
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.sync.database.DayCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The library's days that have photos, newest first, and how many each has. */
class LibraryDays(val days: IntArray, val counts: IntArray) {
    val photos: Int get() = counts.sum()

    fun countOf(day: Int): Int {
        val at = days.asList().binarySearch { day.compareTo(it) }
        return if (at >= 0) counts[at] else 0
    }
}

/**
 * The library's days held in memory: built when the gallery first wants them, kept current while it shows them, and
 * only marked stale while it doesn't, so a reconnect or a background sync costs nothing.
 */
class PhotoDayIndex(
    private val dayCounts: suspend () -> List<DayCount>,
    private val dayOf: suspend (userDate: Long) -> Int?,
    private val photosOn: suspend (day: Int) -> Int,
    // The identity, time zone and photos the days were counted for: any changing means counting again.
    private val countedFor: suspend () -> String,
    changes: Flow<PhotoChange>,
    scope: CoroutineScope,
    private val recountGap: Duration = 2.seconds,
    // For photos that leave with time alone: how often a watched index checks whether countedFor moved.
    recheckEvery: Duration? = null,
    // The time whose day a file is on.
    private val placedAtMs: (HomebaseFile) -> Long = HomebaseFile::sqlUserDateMs,
) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<LibraryDays?>(null)
    // Null: count again before the next look.
    private var builtFor: String? = null
    private val arrived = mutableListOf<HomebaseFile>()
    private val recount = Channel<Unit>(Channel.CONFLATED)
    private val _touched = MutableSharedFlow<Map<Int, List<HomebaseFile>>?>(extraBufferCapacity = 64)
    private val _failed = MutableStateFlow(false)

    /**
     * The days whose photos may have changed, even where their counts didn't, with the files that arrived on each;
     * null for any day, after a full count.
     */
    val touched: Flow<Map<Int, List<HomebaseFile>>?> = _touched

    /** The last full count failed: until one succeeds, there are no days to show. */
    val failed: StateFlow<Boolean> = _failed

    init {
        // Caught per change: reading the key throws while nobody is signed in, and must not end the collection.
        scope.launch { changes.collect { change -> mutex.withLock { orCountAgainLater { note(change) } } } }
        scope.launch {
            for (signal in recount) {
                mutex.withLock { recountArrived() }
                // A backup brings a photo every second or so, often to one busy day that takes tens of ms to count.
                delay(recountGap)
            }
        }
        if (recheckEvery != null) scope.launch {
            current.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                while (watched) {
                    delay(recheckEvery)
                    mutex.withLock { orCountAgainLater { if (builtFor != countedFor()) rebuild(touchUnchanged = builtFor == null) } }
                }
            }
        }
    }

    // A failed count leaves the days stale; the next change while the screen watches counts them again.
    val days: Flow<LibraryDays> = current
        .onSubscription { mutex.withLock { orCountAgainLater { if (builtFor != countedFor()) rebuild() } } }
        .filterNotNull()

    val watched: Boolean get() = current.subscriptionCount.value > 0

    suspend fun recount() = mutex.withLock { orCountAgainLater { rebuild() } }

    /** Photobase is gone: count again from scratch next time. */
    suspend fun forget() = mutex.withLock {
        current.value = LibraryDays(IntArray(0), IntArray(0))
        builtFor = null
        _failed.value = false
        arrived.clear()
    }

    private suspend fun note(change: PhotoChange) {
        if (!watched) {
            builtFor = null
            arrived.clear()
            return
        }
        // After a failure, a forget, or a new time zone: on screen, so count it all now.
        if (builtFor == null || builtFor != countedFor()) {
            arrived.clear()
            orCountAgainLater { rebuild() }
            return
        }
        when (change) {
            PhotoChange.RoundFinished -> {
                arrived.clear()
                orCountAgainLater { rebuild() }
            }
            is PhotoChange.FilesArrived -> {
                arrived += change.files
                recount.trySend(Unit)
            }
        }
    }

    private suspend fun recountArrived() {
        if (builtFor == null || arrived.isEmpty()) return
        val files = arrived.toList()
        arrived.clear()
        orCountAgainLater {
            // A catch-up after time offline: one count of the whole library beats hundreds of days. A new time zone
            // since the count: days counted now mustn't go in among the old ones.
            if (files.size > REBUILD_ABOVE || builtFor != countedFor()) return@orCountAgainLater rebuild()
            // A photo timed by hand may have left a day this change doesn't name: rare, so counted again in full, and
            // the change's own days still touched, so a big day held merges what arrived.
            if (files.any { it.timedByHand() }) rebuild()
            // A quarter hour of photos is on at most two days (a few historical zones were odd minutes from UTC), so
            // its earliest and latest photo settle each one's day without a lookup per photo.
            val byDay = mutableMapOf<Int, MutableList<HomebaseFile>>()
            for (quarter in files.sortedBy(placedAtMs).groupBy { placedAtMs(it).floorDiv(QUARTER_HOUR_MS) }.values) {
                val first = dayOf(placedAtMs(quarter.first()))
                val last = dayOf(placedAtMs(quarter.last()))
                for (file in quarter) {
                    val day = if (first == last) first else dayOf(placedAtMs(file))
                    if (day != null) byDay.getOrPut(day) { mutableListOf() } += file
                }
            }
            put(byDay.keys.map { DayCount(it, photosOn(it)) })
            _touched.emit(byDay)
        }
    }

    private suspend fun rebuild(touchUnchanged: Boolean = true) {
        val key = countedFor()
        val (counted, took) = try {
            measureTimedValue { dayCounts() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _failed.value = true
            throw e
        }
        val days = IntArray(counted.size) { counted[it].day }
        val counts = IntArray(counted.size) { counted[it].photos }
        val held = current.value
        val changed = held == null || !held.days.contentEquals(days) || !held.counts.contentEquals(counts)
        if (changed) current.value = LibraryDays(days, counts)
        builtFor = key
        _failed.value = false
        // Equal counts can still hide a photo replaced by another, unless only time passed.
        if (changed || touchUnchanged) _touched.emit(null)
        Logger.i(tag = TAG) { "counted ${counted.size} days, ${counted.sumOf { it.photos }} photos in $took" }
    }

    private fun put(counted: List<DayCount>) {
        val held = current.value ?: return
        val days = held.days.toMutableList()
        val counts = held.counts.toMutableList()
        var changed = false
        for (day in counted) {
            // Newest first, so the comparison runs the other way.
            val at = days.binarySearch { day.day.compareTo(it) }
            when {
                at >= 0 && day.photos == 0 -> { days.removeAt(at); counts.removeAt(at) }
                at >= 0 && counts[at] != day.photos -> counts[at] = day.photos
                at < 0 && day.photos > 0 -> { days.add(-at - 1, day.day); counts.add(-at - 1, day.photos) }
                else -> continue
            }
            changed = true
        }
        if (changed) current.value = LibraryDays(days.toIntArray(), counts.toIntArray())
    }

    private suspend fun orCountAgainLater(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "couldn't update the day index; counting again next time" }
            builtFor = null
        }
    }

    private companion object {
        const val TAG = "PhotoDayIndex"
        const val REBUILD_ABOVE = 200
        const val QUARTER_HOUR_MS = 15 * 60 * 1000L
    }
}

fun photoDayIndex(store: PhotoGalleryStore, changes: Flow<PhotoChange>, scope: CoroutineScope) = PhotoDayIndex(
    dayCounts = store::dayCounts,
    dayOf = store::dayOf,
    photosOn = store::photosOn,
    countedFor = store::daysCountedFor,
    changes = changes.heardBy(store.gallery),
    scope = scope,
    recheckEvery = 1.minutes.takeIf { store.gallery == PhotoGallery.RecentlyAdded },
    placedAtMs = store.gallery.placedBy::of,
)

private fun HomebaseFile.timedByHand(): Boolean {
    val content = fileMetadata.appData.content?.takeIf { "timeSetAtMs" in it } ?: return false
    return parseRecord<PhotoContent>(content, "photo $fileId")?.timeSetAtMs != null
}
