package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.serialization.OdinSystemSerializer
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
    // None hears none of its drives' events.
    val drives: List<TargetDrive> = emptyList(),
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

// What's the socket's rather than any app's, tried before the apps: false for what it doesn't take.
internal class SocketHandler(val name: String, val handle: suspend (SocketConnection, ClientNotificationPayload) -> Boolean)

/**
 * Hands each frame to whatever on the socket it's for: the socket's own handlers first, then the apps it names. Adds
 * the [added] apps by their sign-ins after the handshake, again whenever one arrives or changes (the server replaces an
 * app's entry). It keeps no list of what the server added: the server sends an app's notifications only to a socket
 * that carries it, so any app one names is on this socket.
 */
internal class SocketRouter(
    val opener: SocketApp,
    private val added: List<SocketApp>,
    private val socketHandlers: List<SocketHandler>,
    private val label: String,
) {
    // A drive event comes once per socket, naming every app on it that hears the drive; the identity's news, once, naming
    // none or the one app it's for.
    constructor(apps: SocketAppSet, label: String) : this(
        apps.opener, apps.added,
        listOf(
            SocketHandler("drive events") { connection, n -> apps.driveEvents.addressed(connection.sharedSecret, n) },
            SocketHandler("identity events") { _, n -> apps.identityEvents.addressed(n) },
        ),
        label,
    )

    private val signingIn = added.mapNotNull { app -> app.session?.let { app to it } }
    private val byId = added.associateBy { it.id }

    private fun other(id: Uuid) = byId[id] ?: SocketApp(id)

    // One connection's adds: the tokens of its last, not sent again until a sign-in changes or the server refuses one.
    private class Adds(val connection: SocketConnection, val socketToken: String) {
        @Volatile
        var lastSent: List<String>? = null

        // Whose the last add's tokens were, in their order, as the server answers.
        @Volatile
        var lastApps: List<SocketApp> = emptyList()
    }

    @Volatile
    private var current: Adds? = null

    /** On the server's handshake answer, off the ordered dispatch, since reading the sign-ins may wait on storage. */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String) {
        if (!answer.addsAppTokens || signingIn.isEmpty() || current?.connection === connection) return
        val adds = Adds(connection, socketToken).also { current = it }
        connection.launch {
            combine(signingIn.map { (_, session) -> session.credentials.credentialsFlow }) { }.collect { add(adds) }
        }
    }

    // Once per server answer that asks for it, never on a timer.
    private fun addAgain(connection: SocketConnection) {
        val adds = current?.takeIf { it.connection === connection } ?: return
        adds.lastSent = null
        connection.launch { add(adds) }
    }

    private suspend fun add(adds: Adds) {
        val (signedIn, options) = try {
            // The server's cap, with the socket's own app making 16.
            val signedIn = signingIn.mapNotNull { (app, session) -> signedIn(session)?.let { app to it } }.take(MAX_APPS_PER_ADD)
            val tokens = signedIn.map { it.second.clientAccessToken }
            // Also the same sign-ins again, as when a start's locked keychain loads them during the first add.
            if (tokens.isEmpty() || tokens == adds.lastSent) {
                if (tokens.isEmpty()) adds.lastSent = null
                return
            }
            val socketTokenId = clientAuthenticationTokenId(adds.socketToken)
            signedIn to signedIn.map { (app, signIn) ->
                AddedAppOptions(signIn.clientAccessToken, sharedSecretProof(socketTokenId, signIn.sharedSecret.unsafeBytes), app.drives)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            return
        }
        adds.lastSent = signedIn.map { it.second.clientAccessToken }
        adds.lastApps = signedIn.map { it.first }
        adds.connection.send("addAppTokens", AddAppTokensRequest(options))
    }

    // Catching up is processing an app's enrollments, harmless to repeat, so an answer a later add replaced costs nothing.
    suspend fun added(connection: SocketConnection, results: List<AddedAppResult>) {
        if (!connection.isOpen) return
        val (added, refused) = results.partition { it.error == null && it.appId != null }
        refused.forEach { Logger.w(tag = "WebSocket") { "$label app ${it.appId} not added: ${it.error ?: "no id in the answer"}" } }
        val adds = current?.takeIf { it.connection === connection }
        // A token answered with no app has its sign-in checked; the check, not the answer's wording, decides. An answer to an
        // earlier add can point at the wrong app, which the check clears.
        results.withIndex().filter { it.value.appId == null }.forEach { (i, _) ->
            adds?.lastApps?.getOrNull(i)?.let { app -> connection.launch { app.refused() } }
        }
        // The server refuses an app whole for one drive it can't read: added again without its drives, once, as they only go.
        val withoutDrives = refused.mapNotNull { it.appId?.let(byId::get) }.filter { it.drives.isNotEmpty() }
        withoutDrives.forEach { app ->
            Logger.w(tag = "WebSocket") { "$label app ${app.id} added again without its drives ${app.drives.map { it.alias }}" }
            app.drives.forEach { app.refuse(it.alias) }
        }
        // A refused app is tried again with its next sign-in, even the same one.
        if (refused.isNotEmpty()) adds?.lastSent = null
        if (withoutDrives.isNotEmpty()) addAgain(connection)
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
        if (notification.notificationType == ClientNotificationType.appGrantsChanged && takenOff(connection, notification)) return
        for (handler in socketHandlers) {
            if (handTo(handler.name, notification) { handler.handle(connection, notification) }) return
        }
        val ids = notification.appIds.orEmpty()
        val apps = buildList {
            if (ids.isEmpty() || opener.id in ids) add(opener)
            ids.filter { it != opener.id }.forEach { add(other(it)) }
        }
        var consumed = false
        for (app in apps) {
            consumed = handTo("app ${app.id}", notification) { app.addressed(connection, notification) } || consumed
            // One app's processInbox moves the drive's whole inbox.
            if (consumed && notification.notificationType == ClientNotificationType.inboxItemReceived) break
        }
        if (!consumed) Logger.i(tag = "WebSocket") { "$label no consumer for ${notification.notificationType} addressed to ${ids.ifEmpty { listOf(opener.id) }}" }
    }

    // An added app the server took off: signed out if its token is refused, else added again.
    private fun takenOff(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
        val app = notification.appIds.orEmpty().singleOrNull()?.let(byId::get) ?: return false
        if (!OdinSystemSerializer.deserialize<AppGrantsChanged>(notification.data).removed) return false
        connection.launch { if (!app.refused()) addAgain(connection) }
        return true
    }

    // One handler's failure mustn't keep the frame from the others.
    private suspend fun handTo(who: String, notification: ClientNotificationPayload, handle: suspend () -> Boolean): Boolean =
        try {
            handle()
        } catch (e: Exception) {
            // Only the dispatch's own cancellation stops the others; a handler's, as a send cancelled, doesn't.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            Logger.e(e, tag = "WebSocket") { "$label $who failed on ${notification.notificationType}" }
            true
        }
}
