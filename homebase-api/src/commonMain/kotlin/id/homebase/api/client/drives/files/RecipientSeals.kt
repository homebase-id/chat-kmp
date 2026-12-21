package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.sealKeyHeader
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.ShareKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * Seals a file's key to each recipient's own copy of the drive it is sent from, so their server takes it as a deposit
 * it can't have locked for them. A recipient whose drive key can't be fetched is left out of the send.
 */
class RecipientSeals(
    private val driveKey: suspend (OdinId, appSlug: String, driveSlug: String) -> ByteArray,
    private val enabled: Boolean = ENABLED,
) {

    constructor(peer: PeerDriveQueryProvider) : this({ recipient, app, drive ->
        ShareKeys.pointOfJwk(peer.drivePublicKey(recipient, app, drive).publicKeyJwk)
    })

    private class Address(val appSlug: String, val driveSlug: String)

    private val lock = Mutex()
    // Public keys, kept for the app's life; a recipient's changed key is refused as 93 and shown failed.
    private val keys = mutableMapOf<Pair<Uuid, OdinId>, ByteArray>()

    /**
     * [keyHeader] sealed for each recipient, in their order: the send goes to these alone, since odin-core takes a
     * Server Share drive's send without one and would lock the key for the rest itself. Null when sends from [driveId]
     * aren't sealed.
     */
    suspend fun seal(driveId: Uuid, recipients: List<OdinId>, keyHeader: KeyHeader): Map<OdinId, EncryptedKeyHeader>? {
        if (!enabled || recipients.isEmpty()) return null
        val address = addresses[driveId] ?: return null
        val sealed = coroutineScope {
            recipients.distinct().map { recipient -> async { recipient to keyOf(driveId, address, recipient)?.let { sealKeyHeader(keyHeader, it) } } }.awaitAll()
        }
        return sealed.mapNotNull { (recipient, header) -> header?.let { recipient to it } }.toMap()
    }

    private suspend fun keyOf(driveId: Uuid, address: Address, recipient: OdinId): ByteArray? {
        lock.withLock { keys[driveId to recipient] }?.let { return it }
        return try {
            driveKey(recipient, address.appSlug, address.driveSlug).also { key -> lock.withLock { keys[driveId to recipient] = key } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "$recipient's ${address.appSlug}/${address.driveSlug} key wasn't fetched: left out of the send" }
            null
        }
    }

    companion object {
        /** Flip to seal Chat's sends while testing; off, every send goes out as before. */
        const val ENABLED = false

        private const val TAG = "RecipientSeals"
        private val addresses = mapOf(SystemDriveConstants.chatDrive.alias to Address(appSlug = "chat", driveSlug = "chat"))
    }
}
