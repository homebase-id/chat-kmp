package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.youauth.AppSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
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
 * The apps on a socket: its own, and the [added] ones it adds by their sign-ins after the handshake, again whenever one
 * arrives or changes (the server replaces an app's entry). It keeps no list of what the server added: the server sends
 * an app's notifications only to a socket that carries it, so any app one names is on this socket.
 */
internal class SocketApps(val own: SocketApp, private val added: List<AddedSocketApp>, private val label: String) {
    private val sessions = added.map { it.client.session }
    private val byId = added.associateBy { it.id }

    // Any other app the server names is on this socket too, as the server sends only to a socket that carries it.
    private fun other(id: Uuid) = byId[id] ?: SocketApp(id)

    // One connection's adds: the tokens of its last, not sent again until a sign-in changes or the server refuses one.
    private class Adds(val connection: SocketConnection) {
        @Volatile
        var lastSent: List<String>? = null
    }

    @Volatile
    private var current: Adds? = null

    /** On the server's handshake answer, off the ordered dispatch, since reading the sign-ins may wait on storage. */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String) {
        if (!answer.addsAppTokens || sessions.isEmpty() || current?.connection === connection) return
        val adds = Adds(connection).also { current = it }
        connection.launch {
            combine(sessions.map { it.credentials.credentialsFlow }) { }.collect { add(adds, socketToken) }
        }
    }

    private suspend fun add(adds: Adds, socketToken: String) {
        val (tokens, options) = try {
            // The server's cap, with the socket's own app making 16.
            val signedIn = sessions.mapNotNull { signedIn(it) }.take(MAX_APPS_PER_ADD)
            val tokens = signedIn.map { it.clientAccessToken }
            // Also the same sign-ins again, as when a start's locked keychain loads them during the first add.
            if (tokens.isEmpty() || tokens == adds.lastSent) {
                if (tokens.isEmpty()) adds.lastSent = null
                return
            }
            val socketTokenId = clientAuthenticationTokenId(socketToken)
            tokens to signedIn.map { AddedAppOptions(it.clientAccessToken, sharedSecretProof(socketTokenId, it.sharedSecret.unsafeBytes)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            return
        }
        adds.lastSent = tokens
        adds.connection.send("addAppTokens", AddAppTokensRequest(options))
    }

    // Catching up is processing an app's enrollments, harmless to repeat, so an answer a later add replaced costs nothing.
    suspend fun added(connection: SocketConnection, results: List<AddedAppResult>) {
        if (!connection.isOpen) return
        val (added, refused) = results.partition { it.error == null && it.appId != null }
        refused.forEach { Logger.w(tag = "WebSocket") { "$label app ${it.appId} not added: ${it.error ?: "no id in the answer"}" } }
        // A refused app is tried again with its next sign-in, even the same one.
        if (refused.isNotEmpty()) current?.takeIf { it.connection === connection }?.lastSent = null
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { other(it.appId!!).catchUp(connection) }
    }

    // One session's failure leaves the others to be added.
    private suspend fun signedIn(session: AppSession) = try {
        if (session.ready()) session.credentials.getActiveCredentials() else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, tag = "WebSocket") { "$label ${session.app.slug}'s sign-in couldn't be read: not added" }
        null
    }

    // A signed-out app stays on the socket until it reconnects: the server has no command to take one off.
    suspend fun route(connection: SocketConnection, notification: ClientNotificationPayload) {
        val ids = notification.appIds.orEmpty()
        val apps = buildList {
            if (ids.isEmpty() || own.id in ids) add(own)
            ids.filter { it != own.id }.forEach { add(other(it)) }
        }
        var consumed = false
        for (app in apps) {
            consumed = handTo(app, connection, notification) || consumed
            // One app's processInbox moves the drive's whole inbox.
            if (consumed && notification.notificationType == ClientNotificationType.inboxItemReceived) break
        }
        if (!consumed) Logger.i(tag = "WebSocket") { "$label no consumer for ${notification.notificationType} addressed to ${ids.ifEmpty { listOf(own.id) }}" }
    }

    // One app's failure mustn't keep the frame from the others it names.
    private suspend fun handTo(app: SocketApp, connection: SocketConnection, notification: ClientNotificationPayload): Boolean =
        try {
            app.addressed(connection, notification)
        } catch (e: Exception) {
            // Only the dispatch's own cancellation stops the others; a handler's, as a send cancelled, doesn't.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            Logger.e(e, tag = "WebSocket") { "$label app ${app.id} failed on ${notification.notificationType}" }
            true
        }
}
