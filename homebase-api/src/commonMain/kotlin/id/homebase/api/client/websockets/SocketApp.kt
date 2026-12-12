package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppSession
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/**
 * An app on the socket, handed what the server addresses to it by [id]. Every app has this shape; whether it opened the
 * socket or was added to it is the socket's business ([SocketAppSet]), and so are drive events and the identity's news.
 */
open class SocketApp internal constructor(
    val id: Uuid,
    // An added app's sign-in, whose token adds it; none for the app the socket opens with.
    internal val session: AppSession? = null,
    private val allDrives: List<TargetDrive> = emptyList(),
) {
    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    @Volatile
    var excludedDriveIds: Set<Uuid> = emptySet()
        private set

    // Not the drives the server refused this socket: a command for one makes the server hang up.
    internal val drives get() = allDrives.filter { it.alias !in excludedDriveIds }

    @Volatile
    internal var closed = false
        private set

    internal fun refuse(drive: Uuid) {
        excludedDriveIds = excludedDriveIds + drive
    }

    /** The one inbox poke per connection, for what arrived while no socket was open, and its circles' enrollments. */
    internal suspend fun catchUp(connection: SocketConnection) {
        for (drive in drives) {
            if (!connection.isOpen) return
            connection.processInbox(drive, id)
        }
        connection.processEnrollments(id)
    }

    /** What the server addressed to this app; false when it has no consumer for it. */
    internal open suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
        when (notification.notificationType) {
            ClientNotificationType.pendingEnrollmentsAwaiting -> {
                Logger.i(tag = "WebSocket") { "Pending enrollments for app $id: ${notification.data.take(200)}" }
                connection.processEnrollments(id)
            }
            // An older server doesn't drain an inbox as items arrive, and Moments has no screen paging it.
            ClientNotificationType.inboxItemReceived ->
                connection.processInbox(OdinSystemSerializer.deserialize<InboxItemReceivedNotification>(notification.data).targetDrive, id)
            ClientNotificationType.authenticationError ->
                Logger.w(tag = "WebSocket") { "App $id lost access: ${notification.data.take(300)}" }
            else -> return false
        }
        return true
    }

    internal fun close() {
        closed = true
    }
}

/** Location on the socket, by its own sign-in. Its own behaviour (its drives, a refused token) comes next. */
class LocationSocketApp(client: AppClient) : SocketApp(client.session.app.id, client.session)
