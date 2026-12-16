package id.homebase.photobase.backup

import kotlin.coroutines.CoroutineContext
import kotlin.uuid.Uuid

enum class BackupMediaType(val code: Long) {
    Image(0),
    Video(1),
    LivePhoto(2);

    companion object {
        fun ofCode(code: Long): BackupMediaType = entries.first { it.code == code }
    }
}

data class DeviceAsset(
    val id: String,
    val mediaType: BackupMediaType,
    val createdAtMs: Long,
    val modifiedAtMs: Long,
    /** Null where the platform can't say before export; hashing fills it in. */
    val sizeBytes: Long?,
    /** Android: its folder, always. iOS: the chosen albums it's in when albums are chosen by id, else its messenger albums. */
    val albumIds: List<String> = emptyList(),
)

data class DeviceChanges(
    val assets: List<DeviceAsset>,
    val deletedIds: List<String>,
    val newCheckpoint: Map<String, String>,
    /** Null when this pass didn't list the device. */
    val listing: DeviceListing?,
)

/**
 * The ids a pass could see, for the ledger to tell a deleted photo from one it merely didn't see.
 * [inChoice] is every asset id in the album choice. [onDevice] is every asset id on the device, whatever the album
 * choice; null when the pass listed only the choice, which finds no deletions. [checked] is false for an id on storage
 * the pass couldn't read, such as an SD card that is out.
 */
class DeviceListing(val onDevice: Set<String>?, val inChoice: Set<String>, val checked: (String) -> Boolean = { true })

data class DeviceAlbum(val id: String, val name: String, val itemCount: Int)

enum class ExportedPartRole { Primary, PairedVideo }

/**
 * [isTemporary] parts live in upload-temp and are deleted by whoever asked for the export; the
 * others are references to the original, read in place.
 */
data class ExportedPart(
    val role: ExportedPartRole,
    val path: String,
    val contentType: String,
    val isTemporary: Boolean,
)

/** [isHashedCopy]: these are the very files that were hashed, so their digest is already known. */
data class ExportedAsset(
    val parts: List<ExportedPart>,
    val fileName: String,
    val isHashedCopy: Boolean = false,
    val facts: LibraryFacts = LibraryFacts(),
)

/** What the phone's library knows of an asset and its file doesn't; see [DeviceChangeSource.export]. */
data class LibraryFacts(
    val folder: String? = null,
    val kinds: Set<String> = emptySet(),
    val favorite: Boolean? = null,
    /** A copy an app made, such as a moment from chat: it goes in at status 20, out of the timeline. */
    val fromApp: Boolean = false,
    /** The id the app it came from gave the picture (UPLOADS.md section 3.8). */
    val sourceHash: Uuid? = null,
)

/** In a run's context when its window is too short to download from cloud storage. */
object NoCloudDownloads : CoroutineContext.Element, CoroutineContext.Key<NoCloudDownloads> {
    override val key: CoroutineContext.Key<*> get() = this
}

/** Not a failure: it waits for a run that may download. */
class AssetNotOnDeviceException : Exception("not on this device")

/** Not a failure: the asset's storage, such as a card that is out, isn't there now. It waits for it. */
class StorageOutException(cause: Throwable? = null) : Exception("its storage isn't there", cause)

/** The asset can't be backed up and retrying won't change that. Becomes a SKIPPED row with [reason]. */
class AssetPermanentlyUnavailableException(val reason: String) : Exception(reason)

/**
 * What changed in the device's photo library.
 *
 * Contract for every implementation:
 * - [changes] given an empty or invalid [checkpoint] (expired token, new MediaStore version) lists
 *   everything in scope. It never throws for a stale checkpoint.
 * - An asset edited on the device comes back in `assets`, with a new `modifiedAtMs`. Where the platform can
 *   tell, `modifiedAtMs` stays put for changes that leave the exported bytes alone (favourite, album, analysis):
 *   a new value makes the ledger read the asset again.
 * - When [wantListing] is true, `listing.onDevice` is not null. Whenever it's not null, whatever was asked, it lists
 *   the whole device, so deletions can be found even where the OS's own delta doesn't report them. It can be
 *   expensive. Otherwise `listing` may be null, or list only the album choice.
 *   A checked photo missing from `onDevice` must be gone from the device, never just outside the album choice or on
 *   storage that isn't there now: the ledger marks it deleted. Android 10+ checks a volume only if it is still mounted
 *   after the listing and every query on it answered; Android 9 has a single external volume, so a card that is out
 *   can't be told from deleted photos there. iOS has no removable storage.
 * - `newCheckpoint` covers everything returned, and is safe to store only after the result has
 *   been committed to the ledger. Interrupted callers redo the work rather than skip it.
 * - [albumIds] is read with [AlbumScope.of]: the camera roll, every album, and albums by id, in any mix; empty is
 *   the camera roll. Partial library access returns only what's granted.
 * - [albums] lists what can be chosen beside the camera roll. Android 10+: folders outside `DCIM/`, which the camera
 *   roll is; Android 9 has no folder paths, so the camera roll is the `Camera` folder and the rest of `DCIM/` is listed.
 *   iOS: the user's albums, leaving out iCloud shared albums (reduced copies, often of other people's photos).
 *   Each carries `itemCount`, the photos and videos in it that the scan would list. Android's folders never share an
 *   item; iOS albums can. A backed-up photo goes into the phone folder of the first album it comes with, and the camera
 *   roll's own photos come with none, so they stay on the timeline. On iOS a camera-roll photo comes only with its
 *   messenger albums ([isMessengerAlbum]), so one in the owner's own "Family" album stays on the timeline.
 * - An asset another app is still writing is left out where the platform marks it (Android 10+'s pending rows).
 *   Android 9 has no such mark, so it lists the asset as soon as MediaStore does.
 * - [export] returns the original bytes, downloading from cloud storage if needed, with no
 *   location or metadata removed. An asset that no longer exists throws
 *   [AssetPermanentlyUnavailableException]. A Live Photo returns the still first, then the video.
 * - [export] also returns the library's [LibraryFacts], null or empty where the platform has no such fact: the
 *   folder is Android's; [PhotoKinds] are iOS's media subtypes and burst, and on Android a screenshot is an image
 *   in the `Screenshots` folder; the favourite mark is iOS's and Android 11's. A photo marked favourite gets the
 *   gallery's heart at its first backup only: a mark set later changes no `modifiedAtMs`, so it isn't sent again.
 * - Under [NoCloudDownloads], [export] doesn't download: an asset it can't read from the device throws
 *   [AssetNotOnDeviceException]. A platform that never downloads has nothing to do for this.
 * - [export] of an asset on storage that isn't there now, such as a card that is out, throws [StorageOutException],
 *   also when the storage goes during the call. A read of an exported part that fails later is an ordinary failure.
 */
interface DeviceChangeSource {
    suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean): DeviceChanges

    suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset

    suspend fun albums(): List<DeviceAlbum>

    /** The camera roll already holds every album (iOS: it is the whole library), so "all albums" adds nothing. */
    val cameraCoversAllAlbums: Boolean get() = false
}
