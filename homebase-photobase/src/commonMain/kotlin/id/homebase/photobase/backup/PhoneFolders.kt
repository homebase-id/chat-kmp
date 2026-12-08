package id.homebase.photobase.backup

import id.homebase.api.crypto.Md5
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * The phone app folder a photo is backed up into: the first of its device albums the owner hasn't kept in the library.
 * A photo of the camera's own folders has none, as the device lists no album for them.
 */
class PhoneFolders(
    private val albums: suspend () -> List<DeviceAlbum>,
    private val settings: () -> BackupSettings,
    /** [DeviceChangeSource.cameraCoversAllAlbums]: an album's default place is then decided by its name. */
    private val cameraCoversAllAlbums: Boolean,
    /** Writes the folder's record unless it has one; throws when it can't, so no photo goes into a folder with none. */
    private val ensure: suspend (id: Uuid, name: String) -> Unit,
) {
    private val lock = Mutex()
    private var names: Map<String, String> = emptyMap()
    // Ids the albums were read again for: a camera photo's folder is never listed, and mustn't cost a read per photo.
    private val askedFor = mutableSetOf<String>()
    private val ensured = mutableSetOf<Uuid>()

    /** Null keeps the photo on the timeline: it's in no album listed, or in one the owner shows in the library. */
    suspend fun of(albumIds: List<String>): Uuid? {
        if (albumIds.isEmpty() || albumIds.any { it in settings().timelineAlbumIds }) return null
        return lock.withLock {
            val unknown = albumIds.filter { it !in names && it !in askedFor }
            if (unknown.isNotEmpty()) {
                names = albums().associate { it.id to it.name }
                askedFor += unknown
            }
            val settings = settings()
            if (albumIds.any { settings.showsInLibrary(it, names[it].orEmpty(), cameraCoversAllAlbums) }) return@withLock null
            val name = albumIds.firstNotNullOfOrNull { names[it]?.takeIf(String::isNotBlank) } ?: return@withLock null
            val folder = phoneFolderName(name)
            val id = phoneFolderId(folder)
            if (id !in ensured) {
                ensure(id, folder)
                ensured += id
            }
            id
        }
    }

    /** Another identity or a new Photos drive: its folders are written again. */
    fun forget() {
        names = emptyMap()
        askedFor.clear()
        ensured.clear()
    }
}

/**
 * Whether the photos of album [id] go on the timeline rather than into its phone folder. Where the camera roll holds
 * every album (iOS), being in an album doesn't mark another app's photo, and PhotoKit doesn't say which app made an
 * album: only one named like a known app defaults to a folder there, so the owner's own albums stay in the library.
 */
internal fun BackupSettings.showsInLibrary(id: String, name: String, cameraCoversAllAlbums: Boolean): Boolean =
    id in timelineAlbumIds || (cameraCoversAllAlbums && id !in folderAlbumIds && appOf(name) == null)

/** The owner's choice for album [id], kept apart from the default so it holds whichever way the default goes. */
internal fun BackupSettings.showInLibrary(id: String, shown: Boolean): BackupSettings =
    if (shown) copy(timelineAlbumIds = timelineAlbumIds + id, folderAlbumIds = folderAlbumIds - id)
    else copy(timelineAlbumIds = timelineAlbumIds - id, folderAlbumIds = folderAlbumIds + id)

/** One folder per app across phones: Android's "WhatsApp Images" and "WhatsApp Video" are the iPhone's "WhatsApp". */
internal fun phoneFolderName(album: String): String = appOf(album) ?: album.trim()

private fun appOf(album: String): String? {
    val name = album.trim()
    return MESSENGERS.firstOrNull { app -> MEDIA_KINDS.any { kind -> name.equals("$app$kind", ignoreCase = true) } }
}

/** The same id from every phone for a folder of that name. */
internal fun phoneFolderId(name: String): Uuid = Md5.toGuidId("photobase-phone-folder:${name.lowercase()}")

private val MESSENGERS = listOf("WhatsApp", "WhatsApp Business", "Telegram", "Signal", "Viber", "WeChat", "Messenger", "Threema")
private val MEDIA_KINDS = listOf("", " Images", " Video", " Videos", " Animated Gifs", " Stickers", " Photos")
