package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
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

/** How long the server gets to answer the handshake, and then the add of the other apps. */
internal const val SERVER_ANSWER_DEADLINE_MS = 10_000L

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
    // Each connection's wait for its add's answer, for what asks for the added apps' drives (ARCHITECT.md, "Listen first").
    private val holds: (Deferred<Unit>) -> Unit = {},
    // An app added with nothing waiting on that has its drives asked for here.
    private val syncNow: (drive: Uuid) -> Unit = {},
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
        holds = { apps.appsAnswered = it },
        syncNow = apps.syncNow,
    )

    private val signingIn = added.mapNotNull { app -> app.session?.let { app to it } }
    private val byId = added.associateBy { it.id }

    private fun other(id: Uuid) = byId[id] ?: SocketApp(id)

    // One connection's adds: the tokens of its last, not sent again until a sign-in changes or the server refuses one.
    private class Adds(val connection: SocketConnection) {
        // Done once the server has answered an add, or won't.
        val answered = CompletableDeferred<Unit>()

        // The apps the server has on this connection, by its answers: one refused or taken off is on it no longer.
        @Volatile
        var confirmed: Set<Uuid> = emptySet()

        @Volatile
        var lastSent: List<String>? = null

        // Whose the last add's tokens were, in their order, as the server answers.
        @Volatile
        var lastApps: List<SocketApp> = emptyList()
    }

    @Volatile
    private var current: Adds? = null

    /**
     * On the server's handshake answer. [holds] has the wait at once, for the sync the client starts on hearing it's connected;
     * the job it returns, started after that, adds the apps off the ordered dispatch, since reading the sign-ins may wait on
     * storage. An answer that hasn't come by [SERVER_ANSWER_DEADLINE_MS], or whose connection closes, is waited for no longer.
     */
    fun handshaken(connection: SocketConnection, answer: ClientNotificationPayload, socketToken: String): Job? {
        if (!answer.addsAppTokens || signingIn.isEmpty() || current?.connection === connection) return null
        val adds = Adds(connection).also { current = it }
        holds(adds.answered)
        connection.launch {
            withTimeoutOrNull(SERVER_ANSWER_DEADLINE_MS) { adds.answered.await() }
                ?: Logger.w(tag = "WebSocket") { "$label no answer to the add of the other apps: their drives sync without it" }
        }.invokeOnCompletion { adds.answered.complete(Unit) }
        return connection.launch(CoroutineStart.LAZY) {
            combine(signingIn.map { (_, session) -> session.credentials.credentialsFlow }) { }.collect { add(adds, socketToken) }
        }
    }

    private suspend fun add(adds: Adds, socketToken: String) {
        val (signedIn, options) = try {
            // The server's cap, with the socket's own app making 16.
            val signedIn = signingIn.mapNotNull { (app, session) -> signedIn(session)?.let { app to it } }.take(MAX_APPS_PER_ADD)
            val tokens = signedIn.map { it.second.clientAccessToken }
            // Also the same sign-ins again, as when a start's locked keychain loads them during the first add.
            if (tokens.isEmpty() || tokens == adds.lastSent) {
                if (tokens.isEmpty()) {
                    adds.lastSent = null
                    // Nothing goes out, so nothing is answered.
                    adds.answered.complete(Unit)
                }
                return
            }
            val socketTokenId = clientAuthenticationTokenId(socketToken)
            signedIn to signedIn.map { (app, signIn) ->
                AddedAppOptions(signIn.clientAccessToken, sharedSecretProof(socketTokenId, signIn.sharedSecret.unsafeBytes), app.drives)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "$label the other apps not added: the socket carries its own app only" }
            adds.answered.complete(Unit)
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
            adds?.lastApps?.getOrNull(i)?.let { app ->
                adds.confirmed -= app.id
                connection.launch { app.refused() }
            }
        }
        adds?.let { it.confirmed -= refused.mapNotNull { r -> r.appId }.toSet() }
        // A refused app is tried again with its next sign-in, even the same one.
        if (refused.isNotEmpty()) adds?.lastSent = null
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { other(it.appId!!).catchUp(connection) }
        if (adds == null) return
        val ids = added.map { it.appId!! }
        // An app that is on the socket only now, with no sync waiting on this answer: signed in later, or answered for late.
        if (!adds.answered.complete(Unit)) ids.filter { it !in adds.confirmed }.forEach { id -> byId[id]?.drives?.forEach { syncNow(it.alias) } }
        adds.confirmed += ids
    }

    /** The server's error frame may be all the answer an add gets: nothing waits for another. */
    fun errored(connection: SocketConnection) {
        current?.takeIf { it.connection === connection }?.answered?.complete(Unit)
    }

    // One session's failure leaves the others to be added.
    private suspend fun signedIn(session: AppSession) = try {
        session.readyCredentials()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, tag = "WebSocket") { "$label ${session.app.slug}'s sign-in couldn't be read: not added" }
        null
    }

    // A signed-out app stays on the socket until it reconnects: the server has no command to take one off.
    suspend fun route(connection: SocketConnection, notification: ClientNotificationPayload) {
        if (notification.notificationType == ClientNotificationType.appGrantsChanged) return grantsChanged(connection, notification)
        for (handler in socketHandlers) {
            if (handTo(handler.name, notification) { handler.handle(connection, notification) }) return
        }
        val ids = notification.appIds.orEmpty()
        val apps = buildList {
            if (ids.isEmpty() || opener.id in ids) add(opener)
            ids.filter { it != opener.id }.forEach { add(other(it)) }
        }
        // map, not any: every app named gets the frame.
        val consumed = apps.map { app -> handTo("app ${app.id}", notification) { app.addressed(connection, notification) } }.any { it }
        if (!consumed) Logger.i(tag = "WebSocket") { "$label no consumer for ${notification.notificationType} addressed to ${ids.ifEmpty { listOf(opener.id) }}" }
    }

    // Only an added app taken off is acted on: odin-core removes one when its token's context can't be built, so its
    // sign-in is checked. Other grant changes have no reader yet.
    private fun grantsChanged(connection: SocketConnection, notification: ClientNotificationPayload) {
        if (!OdinSystemSerializer.deserialize<AppGrantsChanged>(notification.data).removed) return
        val named = notification.appIds.orEmpty().singleOrNull() ?: opener.id
        current?.takeIf { it.connection === connection }?.let { it.confirmed -= named }
        val app = byId[named]
        // The opener's is the server's last word before it closes the socket.
        if (app == null) Logger.w(tag = "WebSocket") { "$label the server took app $named off the socket" } else connection.launch { app.refused() }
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
