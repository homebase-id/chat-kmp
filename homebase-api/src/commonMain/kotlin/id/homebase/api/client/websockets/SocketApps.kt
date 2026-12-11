package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

@Serializable
internal data class AddAppTokensRequest(val apps: List<AddedAppOptions>)

@Serializable
internal data class AddedAppOptions(
    val token: String,
    val sharedSecretProof: SharedSecretEncryptedPayload,
)

/** One per app asked for, in its order: [error] null when it was added; [appId] null when its token was refused outright. */
@Serializable
data class AddedAppResult(val appId: Uuid? = null, val error: String? = null)

internal const val MAX_APPS_PER_ADD = 15

/** The id of a `ClientAuthenticationToken`: its first 16 bytes, a Guid in .NET's byte order. */
internal fun clientAuthenticationTokenId(token64: String): Uuid = uuidOfDotNetBytes(Base64.decode(token64).copyOfRange(0, 16))

/** That the client holds an added app's [appSecret]: the socket's own token id, as a lowercase Guid string, encrypted with it. */
internal suspend fun sharedSecretProof(socketTokenId: Uuid, appSecret: ByteArray): SharedSecretEncryptedPayload =
    CryptoHelper.encryptData(socketTokenId.toString(), appSecret)

/**
 * The other apps a socket carries besides the one it opened with (odin-core #2313): added after the handshake by
 * their sign-ins alone, and each completing its own circles' enrollments, which only the app owning a circle can.
 */
internal class SocketApps(private val signedIn: suspend () -> List<ApiCredentials>, private val label: String) {
    /** On the server's handshake answer: adds the signed-in apps, off the ordered dispatch, since reading them may wait on storage. */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String) {
        if (answer.addsAppTokens) connection.launch { add(connection, socketToken) }
    }

    private suspend fun add(connection: SocketConnection, socketToken: String) {
        val options = try {
            val apps = signedIn()
            if (apps.isEmpty()) return
            val socketTokenId = clientAuthenticationTokenId(socketToken)
            // The server's cap, with the socket's own app making 16.
            apps.take(MAX_APPS_PER_ADD).map {
                AddedAppOptions(it.clientAccessToken, sharedSecretProof(socketTokenId, it.sharedSecret.unsafeBytes))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            return
        }
        connection.command("addAppTokens", OdinSystemSerializer.serialize(AddAppTokensRequest(options)))
    }

    suspend fun added(connection: SocketConnection, results: List<AddedAppResult>) {
        results.filter { it.error != null }.forEach {
            Logger.w(tag = "WebSocket") { "$label app ${it.appId} answered with an error: ${it.error}" }
        }
        val added = results.filter { it.error == null }.mapNotNull { it.appId }
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { processEnrollments(connection, it) }
    }

    /** As the apps the server names, or as the socket's own app when it names none. */
    suspend fun enrollmentsAwaiting(connection: SocketConnection, notification: ClientNotificationPayload) {
        notification.appIds?.takeIf { it.isNotEmpty() }?.forEach { processEnrollments(connection, it) }
            ?: processEnrollments(connection, null)
    }

    companion object {
        /**
         * Finish any circle enrollments queued for [appId], or for the socket's own app without one: another app's client
         * recorded the owner's choice but could not mint grants for drives whose keys only that app holds. A no-op when
         * empty, idempotent when repeated, and a silent no-op without the permission; the queue is durable.
         */
        suspend fun processEnrollments(connection: SocketConnection, appId: Uuid?) =
            connection.command("processEnrollments", "", appId)
    }
}
