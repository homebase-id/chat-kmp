package id.homebase.api.client.peer

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.drives.files.decryptPayload
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * Asks the user's own server to check whether a file exists on a connected peer.
 * The peer-to-peer call is performed server-side; this client only talks to
 * the user's own host (creds.domain) over the standard V2 OwnerOrApp API.
 *
 * Every call logs request + raw response under the `PeerDriveQuery` tag so
 * heal flows (and anything else asking "does the peer hold this file?") can
 * be audited against the wire-level answer without re-running the call.
 */
class PeerDriveQueryProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    suspend fun fileExistsByUniqueId(
        peer: OdinId,
        driveId: Uuid,
        uniqueId: Uuid,
    ): FileExistsOnPeerResponse {
        val creds = requireCreds()
        val url = apiUrl(creds.domain, "/peer/$peer/drives/$driveId/files/by-uid/$uniqueId/exists")
        Logger.i(tag = TAG) {
            "fileExistsByUniqueId: GET peer=${peer.domainName} drive=$driveId uid=$uniqueId"
        }
        val response = encryptedGet(
            url = url,
            token = creds.accessToken,
            secret = creds.secret,
        )
        try {
            throwForFailure(response)
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) {
                "fileExistsByUniqueId: FAIL peer=${peer.domainName} drive=$driveId uid=$uniqueId status=${response.status}"
            }
            throw e
        }
        val body: FileExistsOnPeerResponse = deserialize(response.body)
        Logger.i(tag = TAG) {
            "fileExistsByUniqueId: OK   peer=${peer.domainName} drive=$driveId uid=$uniqueId → exists=${body.exists} versionTag=${body.versionTag}"
        }
        return body
    }

    suspend fun fileExistsByGlobalTransitId(
        peer: OdinId,
        driveId: Uuid,
        globalTransitId: Uuid,
    ): FileExistsOnPeerResponse {
        val creds = requireCreds()
        val url = apiUrl(creds.domain, "/peer/$peer/drives/$driveId/files/by-gtid/$globalTransitId/exists")
        Logger.i(tag = TAG) {
            "fileExistsByGlobalTransitId: GET peer=${peer.domainName} drive=$driveId gtid=$globalTransitId"
        }
        val response = encryptedGet(
            url = url,
            token = creds.accessToken,
            secret = creds.secret,
        )
        try {
            throwForFailure(response)
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) {
                "fileExistsByGlobalTransitId: FAIL peer=${peer.domainName} drive=$driveId gtid=$globalTransitId status=${response.status}"
            }
            throw e
        }
        val body: FileExistsOnPeerResponse = deserialize(response.body)
        Logger.i(tag = TAG) {
            "fileExistsByGlobalTransitId: OK   peer=${peer.domainName} drive=$driveId gtid=$globalTransitId → exists=${body.exists} versionTag=${body.versionTag}"
        }
        return body
    }

    /** [peer]'s write-only public key for one of an app's drives; asks UseTransitWrite here and drive Write there. */
    suspend fun drivePublicKey(peer: OdinId, appSlug: String, driveSlug: String): DrivePublicKey =
        deserialize(getChecked("/peer/${peer.domainName}/apps/$appSlug/drives/$driveSlug/public-key"))

    /**
     * Whether this app's send of [globalTransitId] to [peer]'s [driveId] still waits in this identity's outbox: the one that
     * gave back [sentVersionTag], or any of them without it. Not pending once the outbox is done with it, delivered or not.
     */
    suspend fun sendStatus(peer: OdinId, driveId: Uuid, globalTransitId: Uuid, sentVersionTag: Uuid?): PeerSendStatus {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "/peer/${peer.domainName}/drives/$driveId/files/by-gtid/$globalTransitId/send-status"),
            token = creds.accessToken,
            secret = creds.secret,
            queryString = sentVersionTag?.let { "sentVersionTag=$it" },
        )
        throwForFailure(response)
        return deserialize(response.body)
    }

    /**
     * [peer]'s payload [key] of [fileId], or its thumbnail nearest [thumbSize], decrypted with [keyHeader] (the file's key and
     * the payload's iv, as a peer query returned them); null when the file isn't there or this identity may not read it.
     */
    suspend fun payloadBytes(peer: OdinId, driveId: Uuid, fileId: Uuid, key: String, keyHeader: KeyHeader, thumbSize: Int? = null): ByteArray? {
        val creds = requireCreds()
        val path = "/peer/${peer.domainName}/drives/$driveId/files/$fileId/payload/$key" + thumbSize?.let { "/thumb/$it/$it" }.orEmpty()
        val response = requestBytes(maxBytes = PayloadSizePolicy.RENDER_LIMIT_BYTES) {
            httpClient.get(apiUrl(creds.domain, path)) { bearerAuth(creds.accessToken) }
        }
        if (response.status == 404) return null
        throwForFailure(response)
        return keyHeader.decryptPayload(response.headers, response.bytes)
    }

    companion object { private const val TAG = "PeerDriveQuery" }
}

/** [sending]: being sent now, its result on the way; otherwise [nextAttempt] is when the outbox picks it up again. */
@Serializable
data class PeerSendStatus(val pending: Boolean, val sending: Boolean = false, val attempts: Int = 0, val nextAttempt: Long? = null)

/** [publicKeyCrc32] is not a seal's key id, which is computed from the key itself. */
@Serializable
data class DrivePublicKey(
    val publicKeyJwk: String,
    val publicKeyCrc32: Long = 0,
    val isZeroKnowledge: Boolean = false,
    val sharingModel: String? = null,
)
