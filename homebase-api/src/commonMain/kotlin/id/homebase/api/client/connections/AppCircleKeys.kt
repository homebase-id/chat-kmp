package id.homebase.api.client.connections

import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.OdinClientErrorCode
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
        if (points.isEmpty()) return
        val unsealed = (unsealedMembers ?: keys.getUnsealedMembers(circleId)).filter { it in points }
        if (unsealed.isEmpty()) return
        val own = own(circleId)
        val sealed = unsealed.map { SealedMemberShareKey(it.domainName, ShareKeys.sealCircleKey(own.key, points.getValue(it), circleId, it)) }
        keys.setMemberKeys(circleId, SealedMemberShareKeys(own.locked, sealed))
    }

    /** At sign-out, or when the app's sign-in is refused. */
    suspend fun forget() = lock.withLock { opened.clear() }
}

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

