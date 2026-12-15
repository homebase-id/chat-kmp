package id.homebase.api.client.connections

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ShareKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    /** Couldn't tell: their server out of reach, or a refusal that may be this identity's own. */
    data object Unknown : MemberDriveKey
}

/**
 * [forbidden] is what a 403 means: no drive there, from an older server, unless this app may lack the permission itself.
 * [otherBadRequest] is what a 400 other than InvalidDrive means: also their server out of reach, or an answer ours didn't expect.
 */
suspend fun PeerDriveQueryProvider.memberDriveKey(
    member: OdinId,
    appSlug: String,
    driveSlug: String,
    forbidden: MemberDriveKey = MemberDriveKey.NoDrive,
    otherBadRequest: MemberDriveKey = MemberDriveKey.NoDrive,
): MemberDriveKey {
    val key = try {
        drivePublicKey(member, appSlug, driveSlug)
    } catch (e: OdinApiException) {
        if (e is ForbiddenException) return forbidden
        if (e is NotFoundException || e is ClientException && e.errorCode == OdinClientErrorCode.InvalidDrive) return MemberDriveKey.NoDrive
        if (e is ClientException) return otherBadRequest
        throw e
    }
    // Its server and members hold a collaborative drive's key: sealing to it would share with them too.
    if (!key.isZeroKnowledge || key.sharingModel == "collaborative") return MemberDriveKey.Unsupported
    return MemberDriveKey.Ready(ShareKeys.pointOfJwk(key.publicKeyJwk))
}

fun Map<OdinId, MemberDriveKey>.points(): Map<OdinId, ByteArray> =
    mapNotNull { (id, key) -> (key as? MemberDriveKey.Ready)?.let { id to it.point } }.toMap()

fun Map<OdinId, MemberDriveKey>.unsupported(): List<OdinId> = filterValues { it == MemberDriveKey.Unsupported }.keys.toList()

/** Each of [members]' drive key, from their own server, a few at a time; [lenient] takes an unreachable one as [MemberDriveKey.Unknown]. */
suspend fun PeerDriveQueryProvider.memberDriveKeys(
    members: List<OdinId>,
    appSlug: String,
    driveSlug: String,
    lenient: Boolean = false,
    forbidden: MemberDriveKey = MemberDriveKey.NoDrive,
    otherBadRequest: MemberDriveKey = MemberDriveKey.NoDrive,
): Map<OdinId, MemberDriveKey> =
    members.chunked(PARALLEL).flatMap { chunk ->
        coroutineScope {
            chunk.map { member ->
                async {
                    member to try {
                        memberDriveKey(member, appSlug, driveSlug, forbidden, otherBadRequest)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!lenient) throw e
                        Logger.w(e, TAG) { "$member's drive key not read" }
                        MemberDriveKey.Unknown
                    }
                }
            }.awaitAll()
        }
    }.toMap()

/**
 * The copy of [owner]'s circle key sealed to [self]'s own drive, opened with its [writeOnlyKey], asked for only once
 * there is a copy; null until [owner] seals one, or without the key.
 */
suspend fun CircleShareKeyProvider.mySealedCircleKey(owner: OdinId, circleId: Uuid, self: OdinId, writeOnlyKey: suspend () -> ByteArray?): ByteArray? {
    val sealed = getMySealedKey(owner, circleId) ?: return null
    return writeOnlyKey()?.let { ShareKeys.unsealCircleKey(sealed, it, circleId, self) }
}

/** [fileKey]'s share row for [circleId], locked with that circle's key and bound to the file. */
suspend fun shareRow(circleKey: ByteArray, fileKey: KeyHeader, driveId: Uuid, fileId: Uuid, circleId: Uuid, permissions: Int, expiresAt: Long? = null) =
    ShareRequest(fileId, circleId, permissions, expiresAt, ShareKeys.lockFileKey(circleKey, fileKey.aesKey.toByteArray(), driveId, fileId, circleId))

/** A new file's share row: it has no id yet, so its key is bound to the [globalTransitId] it is uploaded with. */
suspend fun newFileShareRow(circleKey: ByteArray, fileKey: KeyHeader, driveId: Uuid, globalTransitId: Uuid, circleId: Uuid, permissions: Int, expiresAt: Long? = null) =
    ShareRequest(Uuid.NIL, circleId, permissions, expiresAt, ShareKeys.lockFileKeyByGlobalTransitId(circleKey, fileKey.aesKey.toByteArray(), driveId, globalTransitId, circleId))

private const val TAG = "AppCircleKeys"
private const val PARALLEL = 8
