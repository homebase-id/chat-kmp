package id.homebase.chat.moments

import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid

/**
 * The user's Photos library, as moments from chat are copied into it (PHOTOS_SYNC.md section 3.6). Photos implements
 * it; chat decides what to copy and when. Nothing here deletes: a copy and its moment live apart.
 */
interface MomentPhotoLibrary {
    /** Whether Photos is set up on this device, told again at each sign-in, which may have brought its keys. Asks the server nothing. */
    val setUp: Flow<Boolean>

    /** Photos is set up on this device and its drive can be written now. May ask the server: only with something to write. */
    suspend fun isReady(): Boolean

    /**
     * Puts [item] in its chat's album: tags the photo already on the Photos drive, by its source hash or by the bytes
     * received, else uploads a copy, queued until [send]. Throws when it should be tried again.
     */
    suspend fun copy(item: MomentCopyItem): MomentCopyOutcome

    /** Sends what the copies queued. */
    suspend fun send()

    /** The Moments albums on this device, by id, with their names. */
    suspend fun albumNames(): Map<Uuid, String>

    /** [name] as an album keeps it, to compare with [albumNames]. */
    fun storedName(name: String): String

    /** Renames the album; one that isn't there isn't made. */
    suspend fun rename(albumId: Uuid, name: String)
}

data class MomentCopyItem(
    /** The conversation's uniqueId, the same on every device. */
    val albumId: Uuid,
    val albumName: String,
    /** The sender's source hash; null from an older app. */
    val sourceHash: Uuid?,
    /** The message holding the payload, the same on every member's device, and the payload's key in it. */
    val sourceMessageId: Uuid,
    val payloadKey: String,
    /** When the message was sent: the copy's date when its bytes have none. */
    val sentAtMs: Long,
    val fileName: String,
    /** Writes the payload as received to [path], as a save does; false when it couldn't. */
    val write: suspend (path: String) -> Boolean,
    /** The copy's Photos ID when its source decides it rather than its bytes (UPLOADS.md section 5, old moments). */
    val uniqueId: Uuid? = null,
)

enum class MomentCopyOutcome {
    Copied,
    /** A photo already on the drive took the album's tag. */
    Tagged,
    /** Not a photo or video, or deleted from Photos for good before: nothing to do. */
    Skipped,
}
