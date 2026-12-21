package id.homebase.api.client.peer

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkSeal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The point a key is sealed to on a peer's drive of an app's, from their own server. */
sealed interface MemberDriveKey {
    class Ready(val point: ByteArray) : MemberDriveKey

    /** No such drive there yet: sealed to once there is. */
    data object NoDrive : MemberDriveKey

    /** A drive whose key others hold too, or a key that isn't one: never sealed to. */
    data object Unsupported : MemberDriveKey

    /** Couldn't tell: their server out of reach, or a refusal that may be this identity's own. */
    data object Unknown : MemberDriveKey
}

fun Map<OdinId, MemberDriveKey>.points(): Map<OdinId, ByteArray> =
    mapNotNull { (id, key) -> (key as? MemberDriveKey.Ready)?.let { id to it.point } }.toMap()

fun Map<OdinId, MemberDriveKey>.unsupported(): List<OdinId> = filterValues { it == MemberDriveKey.Unsupported }.keys.toList()

/**
 * The one way an app gets a peer's drive key to seal to, through its own server under its own token: build one on the
 * app's [PeerDriveQueryProvider].
 */
class PeerDriveKeys internal constructor(private val publicKey: suspend (OdinId, appSlug: String, driveSlug: String) -> DrivePublicKey) {

    constructor(peer: PeerDriveQueryProvider) : this(peer::drivePublicKey)

    private val lock = Mutex()
    private val kept = mutableMapOf<Triple<OdinId, String, String>, ByteArray>()

    /**
     * [member]'s key, to their own zero-knowledge drive only.
     * [forbidden] is what a 403 means: no drive there, from an older server, unless this app may lack the permission itself.
     * [otherBadRequest] is what a 400 other than InvalidDrive means: also their server out of reach, or an answer ours didn't expect.
     */
    suspend fun key(
        member: OdinId,
        appSlug: String,
        driveSlug: String,
        forbidden: MemberDriveKey = MemberDriveKey.NoDrive,
        otherBadRequest: MemberDriveKey = MemberDriveKey.NoDrive,
    ): MemberDriveKey {
        val key = try {
            publicKey(member, appSlug, driveSlug)
        } catch (e: OdinApiException) {
            return failure(e, forbidden, otherBadRequest)
        }
        // Its server and members hold a collaborative drive's key: sealing to it would share with them too.
        if (!key.isZeroKnowledge || key.sharingModel == "collaborative") return MemberDriveKey.Unsupported
        return MemberDriveKey.Ready(ShareKeys.pointOfJwk(key.publicKeyJwk))
    }

    /** Each of [members]' [key], a few at a time; [lenient] takes an unreachable one as [MemberDriveKey.Unknown]. */
    suspend fun keys(
        members: List<OdinId>,
        appSlug: String,
        driveSlug: String,
        lenient: Boolean = false,
        forbidden: MemberDriveKey = MemberDriveKey.NoDrive,
        otherBadRequest: MemberDriveKey = MemberDriveKey.NoDrive,
    ): Map<OdinId, MemberDriveKey> =
        inChunks(members) { member ->
            try {
                key(member, appSlug, driveSlug, forbidden, otherBadRequest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!lenient) throw e
                Logger.w(e, TAG) { "$member's drive key not read" }
                MemberDriveKey.Unknown
            }
        }

    /**
     * [owner]'s key to whatever drive is there, kept until [forget]; throws as the lookup does, and [InvalidDriveKey]
     * for an answer that isn't a key to seal to.
     */
    suspend fun keptPoint(owner: OdinId, appSlug: String, driveSlug: String): ByteArray {
        val address = Triple(owner, appSlug, driveSlug)
        lock.withLock { kept[address] }?.let { return it }
        val jwk = publicKey(owner, appSlug, driveSlug).publicKeyJwk
        val point = try {
            ShareKeys.pointOfJwk(jwk).also { ZkSeal.seal(byteArrayOf(0), it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InvalidDriveKey(owner, e)
        }
        lock.withLock { kept[address] = point }
        return point
    }

    /**
     * Each of [members]' [keptPoint], a few at a time. Only their own server's word that there's no such drive is
     * [MemberDriveKey.NoDrive], and a key that can't be sealed to [MemberDriveKey.Unsupported]; anything else is
     * [MemberDriveKey.Unknown], ours or a proxy's answer included.
     */
    suspend fun keptKeys(members: List<OdinId>, appSlug: String, driveSlug: String): Map<OdinId, MemberDriveKey> =
        inChunks(members) { member ->
            try {
                MemberDriveKey.Ready(keptPoint(member, appSlug, driveSlug))
            } catch (e: CancellationException) {
                throw e
            } catch (e: InvalidDriveKey) {
                Logger.w(e, TAG) { "$member's drive key can't be sealed to" }
                MemberDriveKey.Unsupported
            } catch (e: Exception) {
                val noDrive = e is NotFoundException && e.fromIdentity || e is ClientException && e.errorCode == OdinClientErrorCode.InvalidDrive
                if (!noDrive) Logger.w(e, TAG) { "$member's drive key not read" }
                if (noDrive) MemberDriveKey.NoDrive else MemberDriveKey.Unknown
            }
        }

    suspend fun forget(member: OdinId, appSlug: String, driveSlug: String) {
        lock.withLock { kept.remove(Triple(member, appSlug, driveSlug)) }
    }

    suspend fun forgetAll() {
        lock.withLock { kept.clear() }
    }

    private fun failure(e: OdinApiException, forbidden: MemberDriveKey, otherBadRequest: MemberDriveKey): MemberDriveKey {
        if (e is ForbiddenException) return forbidden
        if (e is NotFoundException || e is ClientException && e.errorCode == OdinClientErrorCode.InvalidDrive) return MemberDriveKey.NoDrive
        if (e is ClientException) return otherBadRequest
        throw e
    }

    private suspend fun inChunks(members: List<OdinId>, keyOf: suspend (OdinId) -> MemberDriveKey): Map<OdinId, MemberDriveKey> =
        members.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope { chunk.map { member -> async { member to keyOf(member) } }.awaitAll() }
        }.toMap()

    private companion object {
        const val TAG = "PeerDriveKeys"
        const val PARALLEL = 8
    }
}

class InvalidDriveKey(owner: OdinId, cause: Throwable) : IllegalStateException("$owner's drive key can't be sealed to", cause)
