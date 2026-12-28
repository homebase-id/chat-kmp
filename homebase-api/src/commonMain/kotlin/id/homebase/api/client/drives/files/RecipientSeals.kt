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
     * [keyHeader] sealed for each recipient whose key can be had, or null from another drive. Our server seals it for the
     * others if it can; if not, its transfer history says who didn't get the file, and why.
     */
    suspend fun seal(driveId: Uuid, recipients: List<OdinId>, keyHeader: KeyHeader): Map<OdinId, EncryptedKeyHeader>? {
        if (driveId != SystemDriveConstants.chatDrive.alias || recipients.isEmpty()) return null
        val keys = keysOf(recipients.distinct())
        val (ready, without) = keys.entries.partition { it.value is PeerKey.Ready }
        if (without.isNotEmpty()) {
            Logger.w(tag = TAG) { "Not sealed, no Chat drive key: ${without.joinToString { "${it.key} (${it.value})" }}" }
        }
        return ready.associate { (recipient, key) -> recipient to sealKeyHeader(keyHeader, (key as PeerKey.Ready).key.bytes) }
    }

    private companion object {
        const val TAG = "RecipientSeals"

        // As long as odin-core waits before it asks such an identity again.
        val ASK_AGAIN_AFTER = 5.minutes
    }
}
