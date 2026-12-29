package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.util.strictString
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.parsePermissionContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/** An app's grants as its socket's handshake answer carried them; [version] is the server's hash of them, empty when it sent none. */
class HandshakeGrants(val version: String, val permissions: PermissionContext)

/** Chat on the socket: a refused drive is left out, and the UI is told so it can offer to extend permissions. */
class ChatSocketApp(
    app: HomebaseApp,
    drives: List<TargetDrive>,
    private val eventBus: EventBus,
    // For a drive whose key arrived or changed: returns once the sync about to start will read it from the start, or a later one will.
    private val resync: suspend (Uuid) -> Unit = {},
    // At every handshake, the grants once their drive keys are open; null when it brought none to take, so they are still to be read.
    private val onGrants: (HandshakeGrants?) -> Unit = {},
) : SocketApp(app.id, allDrives = drives) {

    @Volatile
    private var closed = false

    private val signIn = ZkKeyStore.signIn

    override fun close() {
        closed = true
    }

    override suspend fun granted(grants: JsonObject?) {
        if (closed) return
        val taken = grants?.let { take(it) }
        if (!closed) onGrants(taken)
    }

    private suspend fun take(grants: JsonObject): HandshakeGrants? {
        try {
            val permissions = parsePermissionContext(grants["permissionContext"] as? JsonObject ?: return null)
            if (!ZkKeyStore.take(permissions, signIn, resync)) {
                // Signed out since the socket was opened: the grants are nobody's, and none are left to be read.
                closed = true
                return null
            }
            return HandshakeGrants(grants.strictString("grantsVersion").orEmpty(), permissions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, tag = "WebSocket") { "The handshake answer's grants couldn't be taken in: they are read from the server instead" }
            return null
        }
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
