package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.sealKeyHeader
import id.homebase.api.client.peer.MemberDriveKey
import id.homebase.api.client.peer.PeerDriveKeys
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import kotlin.uuid.Uuid

/**
 * Seals a Chat file's key to each recipient's own Chat drive key, so their server takes it as a deposit it can't have
 * locked for them. A recipient without a key is left out of the send.
 */
class RecipientSeals(private val keysOf: suspend (List<OdinId>) -> Map<OdinId, MemberDriveKey>) {

    constructor(driveKeys: PeerDriveKeys) : this({ driveKeys.keptKeys(it, APP_SLUG, DRIVE_SLUG) })

    /**
     * [keyHeader] sealed for each recipient, in their order: the send goes to these alone, since odin-core takes a
     * Server Share drive's send without one and would lock the key for the rest itself. Null for a send from another
     * drive; throws when nobody was sealed for only because a server didn't answer, so the outbox tries again.
     */
    suspend fun seal(driveId: Uuid, recipients: List<OdinId>, keyHeader: KeyHeader): Map<OdinId, EncryptedKeyHeader>? {
        if (driveId != SystemDriveConstants.chatDrive.alias || recipients.isEmpty()) return null
        val keys = keysOf(recipients.distinct())
        val sealed = keys.mapNotNull { (recipient, key) -> (key as? MemberDriveKey.Ready)?.let { recipient to sealKeyHeader(keyHeader, it.point) } }.toMap()
        val left = keys.filterValues { it !is MemberDriveKey.Ready }
        if (left.isEmpty()) return sealed
        Logger.w(tag = TAG) { "Left out of the send, no Chat drive key: ${left.entries.joinToString { "${it.key} (${it.value})" }}" }
        if (sealed.isEmpty() && MemberDriveKey.Unknown in left.values) throw RecipientKeysUnreachable(left.keys)
        return sealed
    }

    companion object {
        /** Flip to seal Chat's sends while testing; off, every send goes out as before. */
        const val ENABLED = false

        private const val TAG = "RecipientSeals"
        private const val APP_SLUG = "chat"
        private const val DRIVE_SLUG = "chat"
    }
}

class RecipientKeysUnreachable(recipients: Collection<OdinId>) :
    IllegalStateException("No recipient's Chat drive key could be read: ${recipients.joinToString()}")
