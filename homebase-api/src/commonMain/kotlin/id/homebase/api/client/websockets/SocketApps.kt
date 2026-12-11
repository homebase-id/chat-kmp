package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.youauth.AppSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * An app on the socket: the one it opened with, or one it added. Each catches up as itself on connect, its own drives'
 * inboxes and its circles' enrollments, and is handed what the server addresses to it by [id].
 */
internal open class SocketApp(val id: Uuid) {
    /** The app its commands name: none for the socket's own app, which the server runs them as. */
    open val commandAppId: Uuid? get() = id
    open val drives: List<TargetDrive> get() = emptyList()

    /** The one inbox poke per connection, for what arrived while no socket was open. */
    suspend fun catchUp(connection: SocketConnection) {
        for (drive in drives) {
            if (!connection.isOpen) return
            connection.processInbox(drive, commandAppId)
        }
        connection.processEnrollments(commandAppId)
    }

    /** What the server addressed to this app. Its enrollments are completed as itself; anything else has no consumer here. */
    open suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload) {
        if (notification.notificationType == ClientNotificationType.pendingEnrollmentsAwaiting) {
            Logger.i(tag = "WebSocket") { "Pending enrollments for app $id: ${notification.data.take(200)}" }
            connection.processEnrollments(commandAppId)
        } else {
            Logger.i(tag = "WebSocket") { "No consumer for ${notification.notificationType} addressed to app $id" }
        }
    }
}

/**
 * The apps on a socket: its own, and the [sessions] it adds by their sign-ins after the handshake, again whenever one
 * arrives or changes (the server replaces an app's entry). A notification is handed to each app it names.
 */
internal class SocketApps(val own: SocketApp, private val sessions: List<AppSession>, private val label: String) {
    @Volatile
    private var added: List<SocketApp> = emptyList()

    // Answers come back in the order the adds went out; only the latest add's answer says what the socket carries.
    private val adds = Mutex()
    private var generation = 0L
    private val unanswered = ArrayDeque<Long>()
    private var lastSent: List<String>? = null

    /** On the server's handshake answer, off the ordered dispatch, since reading the sign-ins may wait on storage. */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String) {
        // A new connection carries none of them until the server answers its add.
        added = emptyList()
        if (!answer.addsAppTokens || sessions.isEmpty()) return
        connection.launch {
            adds.withLock { forgetAdds() }
            combine(sessions.map { it.credentials.credentialsFlow }) { }.collect { add(connection, socketToken) }
        }
    }

    private suspend fun add(connection: SocketConnection, socketToken: String) = adds.withLock {
        val (tokens, options) = try {
            // The server's cap, with the socket's own app making 16.
            val signedIn = sessions.filter { it.ready() }.mapNotNull { it.credentials.getActiveCredentials() }.take(MAX_APPS_PER_ADD)
            if (signedIn.isEmpty()) {
                // Signed out: an add still unanswered mustn't put its apps back.
                forgetAdds()
                added = emptyList()
                return@withLock
            }
            val tokens = signedIn.map { it.clientAccessToken }
            // The same sign-ins again, as when a start's locked keychain loads them during the first add.
            if (tokens == lastSent) return@withLock
            val socketTokenId = clientAuthenticationTokenId(socketToken)
            tokens to signedIn.map { AddedAppOptions(it.clientAccessToken, sharedSecretProof(socketTokenId, it.sharedSecret.unsafeBytes)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            return@withLock
        }
        unanswered.addLast(generation)
        lastSent = tokens
        connection.send("addAppTokens", AddAppTokensRequest(options))
    }

    private fun forgetAdds() {
        generation++
        unanswered.clear()
        lastSent = null
    }

    /** The answer, one result per app asked for: each app added catches up as itself. */
    suspend fun added(connection: SocketConnection, results: List<AddedAppResult>) {
        if (!connection.isOpen) return
        val latest = adds.withLock {
            val answers = unanswered.removeFirstOrNull()
            answers == generation && unanswered.isEmpty()
        }
        if (!latest) {
            Logger.d(tag = "WebSocket") { "$label an add's answer a later add or a sign-out replaced" }
            return
        }
        results.filter { it.error != null }.forEach {
            Logger.w(tag = "WebSocket") { "$label app ${it.appId} answered with an error: ${it.error}" }
        }
        added = results.mapNotNull { result -> result.appId?.takeIf { result.error == null }?.let(::SocketApp) }
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { it.catchUp(connection) }
    }

    /** To the socket's own app when it names none or names it; to an added app by its id; to nobody for an id not known yet. */
    suspend fun route(connection: SocketConnection, notification: ClientNotificationPayload) {
        val ids = notification.appIds.orEmpty()
        if (ids.isEmpty() || own.id in ids) handTo(own, connection, notification)
        for (id in ids) {
            if (id == own.id) continue
            added.firstOrNull { it.id == id }?.let { handTo(it, connection, notification) }
                ?: Logger.i(tag = "WebSocket") { "$label ${notification.notificationType} for app $id, not on this socket" }
        }
    }

    // One app's failure mustn't keep the frame from the others it names.
    private suspend fun handTo(app: SocketApp, connection: SocketConnection, notification: ClientNotificationPayload) {
        try {
            app.addressed(connection, notification)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, tag = "WebSocket") { "$label app ${app.id} failed on ${notification.notificationType}" }
        }
    }
}
