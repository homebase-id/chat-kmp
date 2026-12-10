package id.homebase.api.client.connections

import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ShareKeys
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * An app's circle keys: each made once by a device of the app, kept on the server locked with the app's own key
 * ([appKey], which throws when the app isn't signed in here), and sealed to each member's drive.
 */
class AppCircleKeys(private val keys: CircleShareKeyProvider, private val appKey: () -> ByteArray) {
    class Own(val locked: ByteArray, val key: ByteArray)

    private val opened = mutableMapOf<Uuid, Own>()
    private val lock = Mutex()

    suspend fun own(circleId: Uuid): Own = lock.withLock {
        opened[circleId]?.let { return@withLock it }
        val appKey = appKey()
        val locked = keys.getShareKey(circleId) ?: try {
            ShareKeys.lockCircleKey(appKey, ShareKeys.newCircleKey(), circleId).also { keys.setShareKey(circleId, it) }
        } catch (e: ClientException) {
            // Another device set it first: use theirs.
            if (e.errorCode != OdinClientErrorCode.CircleShareKeyAlreadySet) throw e
            checkNotNull(keys.getShareKey(circleId))
        }
        Own(locked, ShareKeys.openCircleKey(appKey, locked, circleId)).also { opened[circleId] = it }
    }

    /** Seals [circleId]'s key to those of its members not sealed to yet ([unsealedMembers], or the server's list) who have a point in [points]. */
    suspend fun seal(circleId: Uuid, points: Map<OdinId, ByteArray>, unsealedMembers: List<OdinId>? = null) {
        val unsealed = (unsealedMembers ?: keys.getUnsealedMembers(circleId)).filter { it in points }
        if (unsealed.isEmpty()) return
        val own = own(circleId)
        val sealed = unsealed.map { SealedMemberShareKey(it.domainName, ShareKeys.sealCircleKey(own.key, points.getValue(it), circleId, it)) }
        keys.setMemberKeys(circleId, SealedMemberShareKeys(own.locked, sealed))
    }

    /** At sign-out, or when the app's sign-in is refused. */
    suspend fun forget() = lock.withLock { opened.clear() }
}

/** The point a member's copy of a circle key is sealed to: their own drive of the app's, from their own server. */
sealed interface MemberDriveKey {
    class Ready(val point: ByteArray) : MemberDriveKey

    /** No such drive there yet: sealed to once there is. */
    data object NoDrive : MemberDriveKey

    /** A drive whose key others hold too: never sealed to. */
    data object Unsupported : MemberDriveKey
}

suspend fun PeerDriveQueryProvider.memberDriveKey(member: OdinId, appSlug: String, driveSlug: String): MemberDriveKey {
    val key = try {
        drivePublicKey(member, appSlug, driveSlug)
    } catch (e: OdinApiException) {
        // No such drive there (404; 400 or 403 from an older server).
        if (e !is NotFoundException && e !is ClientException && e !is ForbiddenException) throw e
        return MemberDriveKey.NoDrive
    }
    // Its server and members hold a collaborative drive's key: sealing to it would share with them too.
    if (!key.isZeroKnowledge || key.sharingModel == "collaborative") return MemberDriveKey.Unsupported
    return MemberDriveKey.Ready(ShareKeys.pointOfJwk(key.publicKeyJwk))
}
