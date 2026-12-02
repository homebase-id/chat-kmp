package id.homebase.photobase.gallery

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.sync.database.PhotoFilter
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/** Where a photo is, by its archival status on the server; photos move between these. */
enum class PhotoShelf(val status: ArchivalStatus) {
    Library(ArchivalStatus.None),
    Archive(ArchivalStatus.Archived),
    Bin(ArchivalStatus.Removed),
}

/** When a photo was taken, or when it reached the Homebase. */
enum class PhotoTime {
    Taken,
    Added;

    fun of(file: HomebaseFile): Long = if (this == Taken) file.sqlUserDateMs() else file.fileMetadata.created.milliseconds

    fun of(item: PhotoGalleryItem): Long = if (this == Taken) item.capturedAtMs else item.backedUpAtMs
}

/** What a gallery shows. */
sealed interface PhotoGallery {
    /** Names its route. */
    val key: String
    val filter: PhotoFilter

    /** The one shelf all its photos are on, which its moves start from; null when they may be on either of two. */
    val shelf: PhotoShelf?

    // No default bodies here: one makes a gallery's own initialiser initialise PhotoGallery, whose companion then
    // lists that gallery while it's still null.
    /** Which of a photo's times puts it on its day and in its place there. */
    val placedBy: PhotoTime

    /** Whether the Library screen lists it while it has no photos. */
    val listedEmpty: Boolean

    /** Whether [file], as it arrived, belongs here now. */
    fun holds(file: HomebaseFile): Boolean

    data class OnShelf(override val shelf: PhotoShelf) : PhotoGallery {
        override val key: String get() = shelf.name
        override val filter: PhotoFilter get() = PhotoFilter.Shelf(shelf.status.value.toLong())
        override val placedBy: PhotoTime get() = PhotoTime.Taken
        override val listedEmpty: Boolean get() = true

        override fun holds(file: HomebaseFile): Boolean = file.isAt(shelf.status)
    }

    /** A binned photo drops out, and is back, still tagged, if restored. */
    sealed interface Tagged : PhotoGallery {
        val tag: Uuid
        override val filter: PhotoFilter get() = PhotoFilter.Tagged(tag, TAGGED_STATUSES)
        override val shelf: PhotoShelf? get() = null
        override val placedBy: PhotoTime get() = PhotoTime.Taken
        override val listedEmpty: Boolean get() = true

        override fun holds(file: HomebaseFile): Boolean = TAGGED_SHELVES.any { file.isAt(it.status) } && tag in file.localTags()
    }

    data object Favorites : Tagged {
        override val key: String = "Favorites"
        override val tag: Uuid = PhotobaseProtocol.FavoriteTag
    }

    /** The photos carrying the album's tag, which is the album record's unique id. */
    data class Album(val id: Uuid) : Tagged {
        override val key: String get() = "$ALBUM_KEY$id"
        override val tag: Uuid get() = id
    }

    /** The library's photos that reached the Homebase in the past day, from a phone's backup or a drop alike. */
    data object RecentlyAdded : PhotoGallery {
        override val key: String = "RecentlyAdded"
        override val shelf: PhotoShelf = PhotoShelf.Library
        override val filter: PhotoFilter get() = PhotoFilter.AddedSince(recentlyAddedSince(), shelf.status.value.toLong())
        override val listedEmpty: Boolean = false
        override val placedBy: PhotoTime = PhotoTime.Added

        override fun holds(file: HomebaseFile): Boolean = Library.holds(file) && placedBy.of(file) >= recentlyAddedSince()
    }

    companion object {
        val Library = OnShelf(PhotoShelf.Library)
        val Archive = OnShelf(PhotoShelf.Archive)
        val Bin = OnShelf(PhotoShelf.Bin)

        /** The galleries the Library screen opens, in its order. */
        val away: List<PhotoGallery> = listOf(Favorites, RecentlyAdded, Archive, Bin)

        fun ofKey(key: String): PhotoGallery? =
            away.firstOrNull { it.key == key } ?: if (key.startsWith(ALBUM_KEY)) Uuid.parseOrNull(key.drop(ALBUM_KEY.length))?.let(::Album) else null
    }
}

private val TAGGED_SHELVES = listOf(PhotoShelf.Library, PhotoShelf.Archive)
internal val TAGGED_STATUSES = TAGGED_SHELVES.map { it.status.value.toLong() }
private const val ALBUM_KEY = "album-"

// Whole minutes: a watched day index counts again each time it moves.
internal fun recentlyAddedSince(nowMs: Long = Clock.System.now().toEpochMilliseconds()): Long =
    nowMs - nowMs.mod(1.minutes.inWholeMilliseconds) - 1.days.inWholeMilliseconds

internal fun HomebaseFile.isAt(status: ArchivalStatus): Boolean =
    fileState == FileState.Active && (fileMetadata.appData.archivalStatus ?: ArchivalStatus.None) == status

internal fun HomebaseFile.localTags(): List<Uuid> = fileMetadata.localAppData?.tags.orEmpty()
