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
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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

// As long as the handshake's own answer gets.
internal const val ADD_ANSWER_DEADLINE_MS = 10_000L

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
 *
 * Listen first, then catch up: an added app's drives are asked for once the server has answered for it
 * ([SocketApp.settled]). An app added with nothing waiting for it has them asked for then, through [catchUp].
 */
internal class SocketRouter(
    val opener: SocketApp,
    private val added: List<SocketApp>,
    private val socketHandlers: List<SocketHandler>,
    private val label: String,
    private val catchUp: (drive: Uuid) -> Unit = {},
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
        apps.catchUp,
    )

    private val signingIn = added.mapNotNull { app -> app.session?.let { app to it } }
    private val byId = added.associateBy { it.id }

    private fun other(id: Uuid) = byId[id] ?: SocketApp(id)

    // One connection's adds: the tokens of its last, not sent again until a sign-in changes or the server refuses one.
    private class Adds(val connection: SocketConnection, val waiting: Map<SocketApp, CompletableDeferred<Unit>>) {
        @Volatile
        var started = false

        // The apps the server has answered for with no error.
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
     * Before the client hears it's connected: the sync that starts then waits for each app's [SocketApp.settled]. One the
     * server leaves unanswered past [ADD_ANSWER_DEADLINE_MS], or whose connection closes, is waited for no longer.
     */
    @OptIn(DelicateCoroutinesApi::class)
    fun expectApps(connection: SocketConnection, answer: ClientNotificationPayload) {
        if (!answer.addsAppTokens || signingIn.isEmpty() || current?.connection === connection) return
        val adds = Adds(connection, signingIn.associate { (app, _) -> app to CompletableDeferred<Unit>().also { app.settled = it } })
        current = adds
        // ATOMIC: on a connection closed meanwhile it still runs to its finally.
        connection.launch(CoroutineStart.ATOMIC) {
            try {
                delay(ADD_ANSWER_DEADLINE_MS)
                val unanswered = adds.waiting.filterValues { !it.isCompleted }.keys
                if (unanswered.isNotEmpty()) Logger.w(tag = "WebSocket") { "$label no answer for ${unanswered.map { it.id }}: their drives sync without it" }
            } finally {
                adds.waiting.values.forEach { it.complete(Unit) }
            }
        }
    }

    /** On the server's handshake answer, off the ordered dispatch, since reading the sign-ins may wait on storage. */
    fun handshaken(connection: SocketConnection, socketToken: String) {
        val adds = current?.takeIf { it.connection === connection && !it.started } ?: return
        adds.started = true
        connection.launch {
            combine(signingIn.map { (_, session) -> session.credentials.credentialsFlow }) { }.collect { add(adds, socketToken) }
        }
    }

    private suspend fun add(adds: Adds, socketToken: String) {
        val (signedIn, options) = try {
            // The server's cap, with the socket's own app making 16.
            val signedIn = signingIn.mapNotNull { (app, session) -> signedIn(session)?.let { app to it } }.take(MAX_APPS_PER_ADD)
            // Not signed in, unreadable or over the cap: the server gets no token for it, so it answers nothing.
            adds.waiting.forEach { (app, waiting) -> if (signedIn.none { it.first === app }) waiting.complete(Unit) }
            val tokens = signedIn.map { it.second.clientAccessToken }
            // Also the same sign-ins again, as when a start's locked keychain loads them during the first add.
            if (tokens.isEmpty() || tokens == adds.lastSent) {
                if (tokens.isEmpty()) adds.lastSent = null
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
            adds.waiting.values.forEach { it.complete(Unit) }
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
        // A refused app is tried again with its next sign-in, even the same one.
        if (refused.isNotEmpty()) adds?.lastSent = null
        Logger.i(tag = "WebSocket") { "$label added ${added.size} of ${results.size} app(s) to the socket" }
        added.forEach { other(it.appId!!).catchUp(connection) }
        if (adds != null) settle(adds, results)
    }

    private fun settle(adds: Adds, results: List<AddedAppResult>) {
        // A refusal names no app: it's the one at its place in the last add.
        results.withIndex().filter { it.value.error != null || it.value.appId == null }
            .forEach { (i, _) -> adds.lastApps.getOrNull(i)?.let { adds.waiting[it]?.complete(Unit) } }
        for (id in results.filter { it.error == null }.mapNotNull { it.appId }) {
            val app = byId[id] ?: continue
            val waitedFor = adds.waiting[app]?.complete(Unit) == true
            // Listening only now, with no sync waiting on it: one that signed in later, or was answered for late.
            if (!waitedFor && id !in adds.confirmed) app.drives.forEach { catchUp(it.alias) }
            adds.confirmed += id
        }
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
