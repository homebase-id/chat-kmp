package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.sealKeyHeader
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * Seals a Chat file's key to each recipient's own Chat drive key, so their server takes it as a deposit it can't have
 * locked for them. A recipient whose drive key can't be fetched is left out of the send.
 */
class RecipientSeals(private val driveKey: suspend (OdinId) -> ByteArray) {

    constructor(peer: PeerDriveQueryProvider) : this({ recipient -> peer.drivePoint(recipient, APP_SLUG, DRIVE_SLUG) })

    private val lock = Mutex()
    // Public keys, kept for the app's life; a recipient's changed key is refused as 93 and shown failed.
    private val keys = mutableMapOf<OdinId, ByteArray>()

    /**
     * [keyHeader] sealed for each recipient, in their order: the send goes to these alone, since odin-core takes a
     * Server Share drive's send without one and would lock the key for the rest itself. Null for a send from another drive.
     */
    suspend fun seal(driveId: Uuid, recipients: List<OdinId>, keyHeader: KeyHeader): Map<OdinId, EncryptedKeyHeader>? {
        if (driveId != SystemDriveConstants.chatDrive.alias || recipients.isEmpty()) return null
        val wanted = recipients.distinct()
        val kept = lock.withLock { wanted.mapNotNull { recipient -> keys[recipient]?.let { recipient to it } }.toMap() }
        val fetched = coroutineScope {
            (wanted - kept.keys).chunked(PARALLEL).flatMap { chunk -> chunk.map { async { it to fetch(it) } }.awaitAll() }
        }.mapNotNull { (recipient, key) -> key?.let { recipient to it } }.toMap()
        if (fetched.isNotEmpty()) lock.withLock { keys += fetched }
        return wanted.mapNotNull { recipient -> (kept[recipient] ?: fetched[recipient])?.let { recipient to sealKeyHeader(keyHeader, it) } }.toMap()
    }

    private suspend fun fetch(recipient: OdinId): ByteArray? = try {
        driveKey(recipient)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, TAG) { "$recipient's Chat drive key wasn't fetched: left out of the send" }
        null
    }

    companion object {
        /** Flip to seal Chat's sends while testing; off, every send goes out as before. */
        const val ENABLED = false

        private const val TAG = "RecipientSeals"
        private const val APP_SLUG = "chat"
        private const val DRIVE_SLUG = "chat"
        private const val PARALLEL = 8
    }
}
