package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.uuidOfDotNetBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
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
 * inboxes and its circles' enrollments, and is handed what the server addresses to it.
 */
internal open class SocketApp {
    /** The id its commands name it by; null for the socket's own app, whose commands name none. */
    open val appId: Uuid? get() = null
    open val drives: List<TargetDrive> get() = emptyList()

    /** The one inbox poke per connection, for what arrived while no socket was open. */
    suspend fun catchUp(connection: SocketConnection) {
        for (drive in drives) {
            if (!connection.isOpen) return
            connection.processInbox(drive, appId)
        }
        connection.processEnrollments(appId)
    }

    /** What the server addressed to this app. Its enrollments are completed as itself; anything else has no consumer here. */
    open suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload) {
        if (notification.notificationType == ClientNotificationType.pendingEnrollmentsAwaiting) {
            connection.processEnrollments(appId)
        } else {
            Logger.d(tag = "WebSocket") { "No consumer for ${notification.notificationType} addressed to app $appId" }
        }
    }
}

/** An app the socket added by its sign-in alone; the server's answer gives its id. */
internal class AddedApp(val credentials: ApiCredentials) : SocketApp() {
    @Volatile
    override var appId: Uuid? = null
}

/**
 * The apps on a socket: its own, and the others it adds after the handshake, again whenever a sign-in arrives or
 * changes (the server replaces an app's entry). A notification is handed to each app it names.
 */
internal class SocketApps(
    val own: SocketApp,
    private val ownAppId: Uuid?,
    private val signedIn: suspend () -> List<ApiCredentials>,
    private val signInChanges: Flow<Unit>,
    private val label: String,
) {
    @Volatile
    private var asked: List<AddedApp> = emptyList()

    @Volatile
    private var added: List<AddedApp> = emptyList()

    /** On the server's handshake answer, off the ordered dispatch, since reading the sign-ins may wait on storage. */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String) {
        if (!answer.addsAppTokens) return
        connection.launch {
            add(connection, socketToken)
            signInChanges.collect { add(connection, socketToken) }
        }
    }

    private suspend fun add(connection: SocketConnection, socketToken: String) {
        val (apps, options) = try {
            // The server's cap, with the socket's own app making 16.
            val apps = signedIn().take(MAX_APPS_PER_ADD).map(::AddedApp)
            if (apps.isEmpty()) return
            val socketTokenId = clientAuthenticationTokenId(socketToken)
            apps to apps.map { AddedAppOptions(it.credentials.clientAccessToken, sharedSecretProof(socketTokenId, it.credentials.sharedSecret.unsafeBytes)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            return
        }
        asked = apps
        connection.send("addAppTokens", AddAppTokensRequest(options))
    }

    /** The answer, one result per app asked for, in order: each app added catches up as itself. */
    suspend fun added(connection: SocketConnection, results: List<AddedAppResult>) {
        if (!connection.isOpen) return
        asked.zip(results).forEach { (app, result) ->
            if (result.error == null) app.appId = result.appId
            else Logger.w(tag = "WebSocket") { "$label app ${result.appId} answered with an error: ${result.error}" }
        }
        added = asked.filter { it.appId != null }
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { it.catchUp(connection) }
    }

    /** To the socket's own app when it names none or names it; to an added app by its id; to nobody for an id not known yet. */
    suspend fun route(connection: SocketConnection, notification: ClientNotificationPayload) {
        val ids = notification.appIds.orEmpty()
        if (ids.isEmpty() || ownAppId == null || ownAppId in ids) own.addressed(connection, notification)
        for (id in ids) {
            if (id == ownAppId) continue
            added.firstOrNull { it.appId == id }?.addressed(connection, notification)
                ?: Logger.d(tag = "WebSocket") { "$label ${notification.notificationType} for app $id, not on this socket" }
        }
    }
}
