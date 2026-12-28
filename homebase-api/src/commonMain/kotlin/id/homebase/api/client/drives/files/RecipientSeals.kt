package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.sealKeyHeader
import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.client.contacts.PeerDrive
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/**
 * Seals a Chat file's key to each recipient's own Chat drive key, so their server takes it as a deposit it can't have
 * locked for them.
 */
class RecipientSeals(private val keysOf: suspend (List<OdinId>) -> Map<OdinId, PeerKey>) {

    // Or a group's every message would wait for the one member whose server doesn't answer.
    constructor(contactKeys: ContactKeys) : this({ contactKeys.driveKeys(it, PeerDrive.Chat, askAgainAfter = ASK_AGAIN_AFTER) })

    /**
     * [keyHeader] sealed for each recipient, in their order. Null when the file goes out unsealed: from another drive, or
     * with a recipient whose key can't be had, since odin-core takes a seal for every recipient or for none. Our server
     * then locks the key for them, which must end before anyone's Chat drive, ours or a recipient's, can be private.
     */
    suspend fun seal(driveId: Uuid, recipients: List<OdinId>, keyHeader: KeyHeader): Map<OdinId, EncryptedKeyHeader>? {
        if (driveId != SystemDriveConstants.chatDrive.alias || recipients.isEmpty()) return null
        val keys = keysOf(recipients.distinct())
        val without = keys.filterValues { it !is PeerKey.Ready }
        if (without.isNotEmpty()) {
            Logger.w(tag = TAG) { "Sent unsealed, no Chat drive key: ${without.entries.joinToString { "${it.key} (${it.value})" }}" }
            return null
        }
        return keys.mapValues { (_, key) -> sealKeyHeader(keyHeader, (key as PeerKey.Ready).key.bytes) }
    }

    private companion object {
        const val TAG = "RecipientSeals"

        // As long as odin-core waits before it asks such an identity again.
        val ASK_AGAIN_AFTER = 5.minutes
    }
}
