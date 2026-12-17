package id.homebase.photobase.backup

import id.homebase.api.crypto.Md5
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * The phone app folder a photo is backed up into: the first of its device albums. A photo of the camera's own folders
 * has none, as the device lists no album for them.
 */
class PhoneFolders(
    private val albums: suspend () -> List<DeviceAlbum>,
    /** Writes the folder's record unless it has one; throws when it can't, so no photo goes into a folder with none. */
    private val ensure: suspend (id: Uuid, name: String) -> Unit,
) {
    private val lock = Mutex()
    private var names: Map<String, String> = emptyMap()
    // Ids the albums were read again for: a camera photo's folder is never listed, and mustn't cost a read per photo.
    private val askedFor = mutableSetOf<String>()
    private val ensured = mutableSetOf<Uuid>()

    /** Null keeps the photo on the timeline: it's in no album listed. */
    suspend fun of(albumIds: List<String>): Uuid? {
        if (albumIds.isEmpty()) return null
        return lock.withLock {
            val unknown = albumIds.filter { it !in names && it !in askedFor }
            if (unknown.isNotEmpty()) {
                names = albums().associate { it.id to it.name }
                askedFor += unknown
            }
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

/** One folder per app across phones: Android's "WhatsApp Images" and "WhatsApp Video" are the iPhone's "WhatsApp". */
internal fun phoneFolderName(album: String): String {
    val name = album.trim()
    return MESSENGERS.firstOrNull { app -> MEDIA_KINDS.any { kind -> name.equals("$app$kind", ignoreCase = true) } } ?: name
}

/** iOS can't tell an app's album from one the owner made, so only these send a camera-roll photo to a phone folder. */
internal fun isMessengerAlbum(album: String): Boolean = phoneFolderName(album) in MESSENGERS

/** The same id from every phone for a folder of that name. */
internal fun phoneFolderId(name: String): Uuid = Md5.toGuidId("photobase-phone-folder:${name.lowercase()}")

private val MESSENGERS = listOf("WhatsApp", "WhatsApp Business", "Telegram", "Signal", "Viber", "WeChat", "Messenger", "Threema")
private val MEDIA_KINDS = listOf("", " Images", " Video", " Videos", " Animated Gifs", " Stickers", " Photos")
