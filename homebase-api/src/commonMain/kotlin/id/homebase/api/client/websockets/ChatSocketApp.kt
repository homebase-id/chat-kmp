package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.parsePermissionContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/** Chat on the socket: a refused drive is left out, and the UI is told so it can offer to extend permissions. */
class ChatSocketApp(
    app: HomebaseApp,
    drives: List<TargetDrive>,
    private val eventBus: EventBus,
    // For a drive whose key arrived or changed: returns once the sync about to start will read it from the start, or a later one will.
    private val resync: suspend (Uuid) -> Unit = {},
) : SocketApp(app.id, allDrives = drives) {

    @Volatile
    private var closed = false

    private val signIn = ZkKeyStore.signIn

    override fun close() {
        closed = true
    }

    override suspend fun granted(grants: JsonObject?) {
        if (closed) return
        val permissionContext = grants?.get("permissionContext") as? JsonObject ?: return
        try {
            ZkKeyStore.take(parsePermissionContext(permissionContext), signIn, resync)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, tag = "WebSocket") { "The handshake answer's grants couldn't be taken in: the grants request brings the drive keys" }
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
