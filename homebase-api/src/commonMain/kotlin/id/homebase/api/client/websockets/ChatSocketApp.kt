package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.HomebaseApp
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/** Chat on the socket: a refused drive is left out, and the UI is told so it can offer to extend permissions. */
class ChatSocketApp(app: HomebaseApp, drives: List<TargetDrive>, private val eventBus: EventBus) :
    SocketApp(app.id, allDrives = drives) {

    @Volatile
    private var closed = false

    override fun close() {
        closed = true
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
