package id.homebase.photobase.backup

import kotlin.coroutines.CoroutineContext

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
    val albumIds: List<String> = emptyList(),
)

data class DeviceChanges(
    val assets: List<DeviceAsset>,
    val deletedIds: List<String>,
    val newCheckpoint: Map<String, String>,
    /** Every asset id on the device in scope; null when this pass didn't list them. The ledger diffs against it. */
    val currentIds: Set<String>?,
)

data class DeviceAlbum(val id: String, val name: String)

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

/**
 * What the phone's library knows of an asset and its file doesn't, read at export. Null or empty where the platform
 * has no such fact: [folder] is Android's, most [kinds] are iOS's, [favorite] needs Android 11.
 */
data class LibraryFacts(val folder: String? = null, val kinds: Set<String> = emptySet(), val favorite: Boolean? = null)

/** The library's own kinds of photo and video, named the same on every platform. */
object PhotoKinds {
    const val SCREENSHOT = "screenshot"
    const val PANORAMA = "panorama"
    const val HDR = "hdr"
    const val PORTRAIT = "portrait"
    const val BURST = "burst"
    const val SLOW_MOTION = "slowMotion"
    const val TIMELAPSE = "timelapse"
    const val CINEMATIC = "cinematic"
}

/** In a run's context when its window is too short to download from cloud storage. */
object NoCloudDownloads : CoroutineContext.Element, CoroutineContext.Key<NoCloudDownloads> {
    override val key: CoroutineContext.Key<*> get() = this
}

/** Not a failure: it waits for a run that may download. */
class AssetNotOnDeviceException : Exception("not on this device")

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
 * - When [wantCurrentIds] is true, `currentIds` is the complete id set in scope, so deletions can
 *   be found even where the OS's own delta doesn't report them. It can be expensive; short budgets
 *   don't ask for it.
 * - `newCheckpoint` covers everything returned, and is safe to store only after the result has
 *   been committed to the ledger. Interrupted callers redo the work rather than skip it.
 * - [albumIds] is read with [AlbumScope.of]: the camera roll, every album, and albums by id, in any mix; empty is
 *   the camera roll. Partial library access returns only what's granted.
 * - [albums] lists what can be chosen beside the camera roll. Android 10+: folders outside `DCIM/`, which the camera
 *   roll is; Android 9 has no folder paths, so the camera roll is the `Camera` folder and the rest of `DCIM/` is listed.
 *   iOS: the user's albums, leaving out iCloud shared albums (reduced copies, often of other people's photos).
 * - [export] returns the original bytes, downloading from cloud storage if needed, with no
 *   location or metadata removed. An asset that no longer exists throws
 *   [AssetPermanentlyUnavailableException]. A Live Photo returns the still first, then the video.
 * - Under [NoCloudDownloads], [export] doesn't download: an asset it can't read from the device throws
 *   [AssetNotOnDeviceException]. A platform that never downloads has nothing to do for this.
 */
interface DeviceChangeSource {
    suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantCurrentIds: Boolean): DeviceChanges

    suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset

    suspend fun albums(): List<DeviceAlbum>

    /** The camera roll already holds every album (iOS: it is the whole library), so "all albums" adds nothing. */
    val cameraCoversAllAlbums: Boolean get() = false
}
