package id.homebase.photobase.backup

import id.homebase.api.crypto.Md5
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * The phone app folder a photo is backed up into: its first listed album's, unless any of its albums shows in the
 * library. A photo of the camera's own folders has none, as the device lists no album for them.
 */
class PhoneFolders(
    private val albums: suspend () -> List<DeviceAlbum>,
    private val settings: () -> BackupSettings,
    /** Writes the folder's record unless it has one; throws when it can't, so no photo goes into a folder with none. */
    private val ensure: suspend (id: Uuid, name: String) -> Unit,
) {
    private val lock = Mutex()
    private var known: Map<String, DeviceAlbum> = emptyMap()
    // Ids the albums were read again for: a camera photo's folder is never listed, and mustn't cost a read per photo.
    private val askedFor = mutableSetOf<String>()
    private val ensured = mutableSetOf<Uuid>()

    /** Null keeps the photo on the timeline: it's in no album listed, or in one the owner shows in the library. */
    suspend fun of(albumIds: List<String>): Uuid? {
        if (albumIds.isEmpty() || albumIds.any { it in settings().timelineAlbumIds }) return null
        return lock.withLock {
            val unknown = albumIds.filter { it !in known && it !in askedFor }
            if (unknown.isNotEmpty()) {
                known = albums().associateBy { it.id }
                askedFor += unknown
            }
            val listed = albumIds.mapNotNull { known[it] }
            if (listed.any(settings()::showsInLibrary)) return@withLock null
            val name = listed.firstNotNullOfOrNull { it.name.takeIf(String::isNotBlank) } ?: return@withLock null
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
        known = emptyMap()
        askedFor.clear()
        ensured.clear()
    }
}

/** The owner's choice where there is one, else [DeviceAlbum.libraryByDefault]. */
internal fun BackupSettings.showsInLibrary(album: DeviceAlbum): Boolean =
    album.id in timelineAlbumIds || (album.libraryByDefault && album.id !in folderAlbumIds)

internal fun BackupSettings.withAlbumInLibrary(id: String, shown: Boolean): BackupSettings =
    if (shown) copy(timelineAlbumIds = timelineAlbumIds + id, folderAlbumIds = folderAlbumIds - id)
    else copy(timelineAlbumIds = timelineAlbumIds - id, folderAlbumIds = folderAlbumIds + id)

/** One folder per app across phones: Android's "WhatsApp Images" and "WhatsApp Video" are the iPhone's "WhatsApp". */
internal fun phoneFolderName(album: String): String = appOf(album) ?: album.trim()

/** The app whose own album this is, by name, or null. */
internal fun appOf(album: String): String? = APP_ALBUMS[album.trim().lowercase()]

/** The same id from every phone for a folder of that name. */
internal fun phoneFolderId(name: String): Uuid = Md5.toGuidId("photobase-phone-folder:${name.lowercase()}")

private val MESSENGERS = listOf("WhatsApp", "WhatsApp Business", "Telegram", "Signal", "Viber", "WeChat", "Messenger", "Threema")
private val MEDIA_KINDS = listOf("", " Images", " Video", " Videos", " Animated Gifs", " Stickers", " Photos")
private val APP_ALBUMS = MESSENGERS.flatMap { app -> MEDIA_KINDS.map { kind -> "$app$kind".lowercase() to app } }.toMap()
