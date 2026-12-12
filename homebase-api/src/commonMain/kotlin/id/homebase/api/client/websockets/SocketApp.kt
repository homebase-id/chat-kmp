package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppClient
import kotlin.uuid.Uuid

/** An app on the socket: the one it opened with, or one it added, handed what the server addresses to it by [id]. */
open class SocketApp internal constructor(val id: Uuid) {
    // None for the socket's own app, which the server runs its commands as.
    internal open val commandAppId: Uuid? get() = id
    // An added app's: none to poke, since only servers that drain an inbox as items arrive add apps.
    internal open val drives: List<TargetDrive> get() = emptyList()

    /** The one inbox poke per connection, for what arrived while no socket was open, and its circles' enrollments. */
    internal suspend fun catchUp(connection: SocketConnection) {
        for (drive in drives) {
            if (!connection.isOpen) return
            connection.processInbox(drive, commandAppId)
        }
        connection.processEnrollments(commandAppId)
    }

    /** What the server addressed to this app; false when it has no consumer for it. */
    internal open suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
        when (notification.notificationType) {
            ClientNotificationType.pendingEnrollmentsAwaiting -> {
                Logger.i(tag = "WebSocket") { "Pending enrollments for app $id: ${notification.data.take(200)}" }
                connection.processEnrollments(commandAppId)
            }
            // An older server doesn't drain an inbox as items arrive, and Moments has no screen paging it.
            ClientNotificationType.inboxItemReceived ->
                connection.processInbox(OdinSystemSerializer.deserialize<InboxItemReceivedNotification>(notification.data).targetDrive, commandAppId)
            ClientNotificationType.authenticationError ->
                Logger.w(tag = "WebSocket") { "App $id lost access: ${notification.data.take(300)}" }
            else -> return false
        }
        return true
    }

    // What it started that outlives a connection, ended with the socket.
    internal open fun close() {}
}

/** An app the sign-in brought, on the socket by its own token. */
class AddedSocketApp internal constructor(internal val client: AppClient) : SocketApp(client.session.app.id)
