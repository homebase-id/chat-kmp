package id.homebase.api.client.peer

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.contacts.P384
import id.homebase.api.client.contacts.PeerDrive
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.contacts.PublicKey
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkSeal
import kotlinx.coroutines.CancellationException

/** One drive's key asked of this identity's server, for what the device holds no keys of: [ContactKeys]' fallback. */
internal class PeerDriveKeys(private val publicKey: suspend (OdinId, appSlug: String, driveSlug: String) -> DrivePublicKey) {

    /**
     * Only their own server's word that there's no such drive is [PeerKey.NoDrive], and a key that can't be sealed to
     * [PeerKey.Unsupported]; anything else is [PeerKey.Unknown], ours or a proxy's answer included.
     */
    suspend fun lookup(member: OdinId, drive: PeerDrive): PeerKey {
        val answer = try {
            publicKey(member, drive.appSlug, drive.driveSlug)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val noDrive = e is NotFoundException && e.fromIdentity || e is ClientException && e.errorCode == OdinClientErrorCode.InvalidDrive
            if (noDrive) return PeerKey.NoDrive
            Logger.w(e, TAG) { "$member's drive key not read" }
            return PeerKey.Unknown(e)
        }
        val point = runCatching { ShareKeys.pointOfJwk(answer.publicKeyJwk) }.getOrNull()
        if (point == null || !ZkSeal.canSealTo(point)) {
            Logger.w(tag = TAG) { "$member's drive key can't be sealed to" }
            return PeerKey.Unsupported
        }
        return PeerKey.Ready(PublicKey(P384, point, ZkSeal.driveKeyId(point)), answer.isZeroKnowledge, answer.sharingModel)
    }

    private companion object {
        const val TAG = "PeerDriveKeys"
    }
}
