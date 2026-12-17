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

/**
 * Where a photo is, by its archival status on the server; photos move between these. A photo from a phone app folder
 * has [inPhoneFolder] instead, and a copy from an app [fromApp]; each keeps it as it moves, so it goes back where it came from.
 */
enum class PhotoShelf(val status: ArchivalStatus) {
    Library(ArchivalStatus.None),
    Archive(ArchivalStatus.Archived),
    Bin(ArchivalStatus.Removed);

    /** Every status a photo here has, one per band, in the bands' order. */
    val statuses = PhotoBand.entries.map { ArchivalStatus(status.value + it.offset) }

    val inPhoneFolder = statuses[PhotoBand.PhoneFolder.ordinal]

    val fromApp = statuses[PhotoBand.FromApp.ordinal]

    /** A photo's status here, by its status on [from]; a photo from a phone folder or an app stays one. */
    fun movesFrom(from: PhotoShelf): Map<ArchivalStatus, ArchivalStatus> = from.statuses.zip(statuses).toMap()

    /** What the gallery of this shelf shows: the timeline leaves out the phone folders' photos and the apps' copies. */
    internal val shown: List<ArchivalStatus> get() = if (this == Library) listOf(status) else statuses

    companion object {
        /** Where a photo with [status] is; null for a status Photos doesn't use. */
        fun of(status: ArchivalStatus): PhotoShelf? = entries.firstOrNull { status in it.statuses }
    }
}

/** Where a photo came from, which it keeps on every shelf. */
enum class PhotoBand(internal val offset: Int) {
    Own(0),
    PhoneFolder(PhotobaseProtocol.PhoneFolderStatus),
    FromApp(PhotobaseProtocol.FromAppStatus);

    companion object {
        fun of(status: ArchivalStatus): PhotoBand? = PhotoShelf.of(status)?.let { entries[it.statuses.indexOf(status)] }
    }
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
        override val filter: PhotoFilter get() = PhotoFilter.Shelf(shelf.shown.longs())
        override val placedBy: PhotoTime get() = PhotoTime.Taken
        override val listedEmpty: Boolean get() = true

        override fun holds(file: HomebaseFile): Boolean = shelf.shown.any { file.isAt(it) }
    }

    /** A binned photo drops out, and is back, still tagged, if restored. */
    sealed interface Tagged : PhotoGallery {
        val tag: Uuid
        override val filter: PhotoFilter get() = PhotoFilter.Tagged(tag, AlbumKind.Album.shown.longs())
        override val shelf: PhotoShelf? get() = null
        override val placedBy: PhotoTime get() = PhotoTime.Taken
        override val listedEmpty: Boolean get() = true

        override fun holds(file: HomebaseFile): Boolean = AlbumKind.Album.shown.any { file.isAt(it) } && tag in file.localTags()
    }

    /** An album's or a phone folder's photos, named by its record. */
    sealed interface OfRecord : PhotoGallery {
        val id: Uuid
        val kind: AlbumKind
    }

    data object Favorites : Tagged {
        override val key: String = "Favorites"
        override val tag: Uuid = PhotobaseProtocol.FavoriteTag
    }

    /** The photos carrying the album's tag, which is the album record's unique id. */
    data class Album(override val id: Uuid) : Tagged, OfRecord {
        override val key: String get() = "$ALBUM_KEY$id"
        override val tag: Uuid get() = id
        override val kind: AlbumKind get() = AlbumKind.Album
    }

    /** A chat's moments copied into Photos, carrying its album's tag, the conversation's unique id. */
    data class MomentsAlbum(override val id: Uuid) : Tagged, OfRecord {
        override val key: String get() = "$MOMENTS_ALBUM_KEY$id"
        override val tag: Uuid get() = id
        override val kind: AlbumKind get() = AlbumKind.Moments
    }

    /** The photos backed up from the phone app folder of that name (WhatsApp, Screenshots), from every phone. */
    data class PhoneFolder(override val id: Uuid) : OfRecord {
        override val key: String get() = "$PHONE_FOLDER_KEY$id"
        override val kind: AlbumKind get() = AlbumKind.PhoneFolder
        override val shelf: PhotoShelf get() = PhotoShelf.Library
        override val filter: PhotoFilter get() = PhotoFilter.Grouped(id, kind.shown.longs())
        override val placedBy: PhotoTime get() = PhotoTime.Taken
        override val listedEmpty: Boolean get() = true

        override fun holds(file: HomebaseFile): Boolean = kind.shown.any { file.isAt(it) } && file.fileMetadata.appData.groupId == id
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

    /** The copies from apps not added to the library: their albums show them too, but a copy in none shows only here. */
    data object FromApps : PhotoGallery {
        override val key: String = "FromApps"
        override val shelf: PhotoShelf = PhotoShelf.Library
        override val filter: PhotoFilter get() = PhotoFilter.Shelf(listOf(shelf.fromApp).longs())
        override val listedEmpty: Boolean = false
        override val placedBy: PhotoTime = PhotoTime.Taken

        override fun holds(file: HomebaseFile): Boolean = file.isAt(shelf.fromApp)
    }

    companion object {
        val Library = OnShelf(PhotoShelf.Library)
        val Archive = OnShelf(PhotoShelf.Archive)
        val Bin = OnShelf(PhotoShelf.Bin)

        /** The galleries the Library screen opens, in its order. */
        val away: List<PhotoGallery> = listOf(Favorites, RecentlyAdded, FromApps, Archive, Bin)

        fun ofKey(key: String): PhotoGallery? =
            away.firstOrNull { it.key == key } ?: key.idAfter(ALBUM_KEY)?.let(::Album) ?: key.idAfter(PHONE_FOLDER_KEY)?.let(::PhoneFolder)
                ?: key.idAfter(MOMENTS_ALBUM_KEY)?.let(::MomentsAlbum)

        private fun String.idAfter(prefix: String): Uuid? = if (startsWith(prefix)) Uuid.parseOrNull(drop(prefix.length)) else null
    }
}

private const val ALBUM_KEY = "album-"
private const val PHONE_FOLDER_KEY = "phone-folder-"
private const val MOMENTS_ALBUM_KEY = "moments-album-"

internal fun List<ArchivalStatus>.longs(): List<Long> = map { it.value.toLong() }

// Whole minutes: a watched day index counts again each time it moves.
internal fun recentlyAddedSince(nowMs: Long = Clock.System.now().toEpochMilliseconds()): Long =
    nowMs - nowMs.mod(1.minutes.inWholeMilliseconds) - 1.days.inWholeMilliseconds

internal fun HomebaseFile.isAt(status: ArchivalStatus): Boolean = fileState == FileState.Active && archival == status

internal val HomebaseFile.archival: ArchivalStatus get() = fileMetadata.appData.archivalStatus ?: ArchivalStatus.None

internal fun HomebaseFile.localTags(): List<Uuid> = fileMetadata.localAppData?.tags.orEmpty()
