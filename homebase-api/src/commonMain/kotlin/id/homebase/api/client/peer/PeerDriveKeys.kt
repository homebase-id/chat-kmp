package id.homebase.api.client.peer

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.contacts.PeerDrive
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.contacts.PublicKey
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkSeal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One drive's key asked of this identity's server, for what the device holds no keys of: [ContactKeys]' fallback. */
internal class PeerDriveKeys(private val publicKey: suspend (OdinId, appSlug: String, driveSlug: String) -> DrivePublicKey) {

    private val lock = Mutex()
    private val kept = mutableMapOf<Pair<OdinId, PeerDrive>, PeerKey.Ready>()

    /**
     * Only their own server's word that there's no such drive is [PeerKey.NoDrive], and a key that can't be sealed to
     * [PeerKey.Unsupported]; anything else is [PeerKey.Unknown], ours or a proxy's answer included. A key is kept until [forget].
     */
    suspend fun lookup(member: OdinId, drive: PeerDrive): PeerKey {
        lock.withLock { kept[member to drive] }?.let { return it }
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
        val point = try {
            ShareKeys.pointOfJwk(answer.publicKeyJwk).also { ZkSeal.seal(byteArrayOf(0), it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "$member's drive key can't be sealed to" }
            return PeerKey.Unsupported
        }
        val ready = PeerKey.Ready(PublicKey(P384, point, "zkseal1:${ZkSeal.keyId(point)}"), answer.isZeroKnowledge, answer.sharingModel)
        lock.withLock { kept[member to drive] = ready }
        return ready
    }

    suspend fun forget(member: OdinId) {
        lock.withLock { kept.keys.removeAll { it.first == member } }
    }

    suspend fun forgetAll() {
        lock.withLock { kept.clear() }
    }

    private companion object {
        const val TAG = "PeerDriveKeys"
        const val P384 = "P-384"
    }
}
