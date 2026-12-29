package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.parsePermissionContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/** An app's grants as its socket's handshake answer carried them; [version] is the server's hash of them, empty when it sent none. */
class HandshakeGrants(val version: String, val permissions: PermissionContext)

/**
 * Chat on the socket: a refused drive is left out, and the UI is told so it can offer to extend permissions. Its grants
 * come with the handshake answer, so the sync a connect starts has the drive keys.
 */
class ChatSocketApp(
    app: HomebaseApp,
    drives: List<TargetDrive>,
    private val eventBus: EventBus,
    // For a drive whose key arrived or changed: returns once the sync about to start will read it from the start, or a later one will.
    private val resync: suspend (Uuid) -> Unit = {},
    // The grants once their drive keys are open; null when the handshake answer brought none to take, so they are still to be read.
    // At every handshake: whether the same ones need anything done again is the caller's.
    private val onGrants: (HandshakeGrants?) -> Unit = {},
) : SocketApp(app.id, allDrives = drives) {

    @Volatile
    private var closed = false

    override fun close() {
        closed = true
    }

    override suspend fun granted(grants: JsonObject?) {
        if (closed) return
        val taken = grants?.let { take(it) }
        if (!closed) onGrants(taken)
    }

    private suspend fun take(grants: JsonObject): HandshakeGrants? = try {
        (grants["permissionContext"] as? JsonObject)?.let(::parsePermissionContext)?.takeIf { ZkKeyStore.take(it, resync) }
            ?.let { HandshakeGrants((grants["grantsVersion"] as? JsonPrimitive)?.contentOrNull.orEmpty(), it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(e, tag = "WebSocket") { "The handshake answer's grants couldn't be taken in: they are read from the server instead" }
        null
    }

    override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean =
        when (notification.notificationType) {
            ClientNotificationType.appNotificationAdded -> true
            ClientNotificationType.authenticationError -> {
                handleAuthError(notification)
                true
            }
            else -> super.addressed(connection, notification)
        }

    // Per drive: going offline would pause every drive's sync. The drive is left out from the next connection on.
    private suspend fun handleAuthError(notification: ClientNotificationPayload) {
        if (closed) return
        val message = notification.data
        Logger.w("WebSocket auth error (non-fatal): [$message]")

        // "Unauthorized to read to drive [<uuid>]"
        val uuidRegex = Regex("\\[([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})]")
        val match = uuidRegex.find(message)
        if (match != null) {
            val alias = runCatching { Uuid.parse(match.groupValues[1]) }.getOrNull()
            if (alias != null) {
                refuse(alias)
                Logger.w("Drive $alias excluded from future WebSocket subscriptions")
            }
        }

        eventBus.emit(BackendEvent.DriveAuthorizationFailed(message))
    }
}
