package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/**
 * An app on the socket, handed what the server addresses to it by [id]. Every app has this shape; whether it opened the
 * socket or was added to it is [SocketAppSet]'s.
 */
open class SocketApp internal constructor(
    val id: Uuid,
    // An added app's own clients, whose sign-in adds it; none for the app the socket opens with.
    private val client: AppClient? = null,
    private val allDrives: List<TargetDrive> = emptyList(),
) {
    constructor(client: AppClient, drives: List<TargetDrive>) : this(client.session.app.id, client, drives)

    internal val session: AppSession? get() = client?.session

    // Done once the live connection has this app on it, or won't have; one per connection, [SocketRouter]'s to set.
    @Volatile
    internal var settled: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    @Volatile
    var excludedDriveIds: Set<Uuid> = emptySet()
        private set

    // Not the drives the server refused this socket: a command for one makes the server hang up.
    internal val drives get() = allDrives.filter { it.alias !in excludedDriveIds }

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
            ClientNotificationType.authenticationError ->
                Logger.w(tag = "WebSocket") { "App $id lost access: ${notification.data.take(300)}" }
            else -> return false
        }
        return true
    }

    /** The server took this app off the socket, or wouldn't add it: its sign-in is checked, and dropped if refused. Whether it was. */
    internal suspend fun refused(): Boolean {
        if (client == null || !client.session.signedIn) return false
        return try {
            client.signOutIfRefused().also { if (it) Logger.w(tag = "WebSocket") { "App $id's sign-in was refused: signed out until it signs in again" } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "WebSocket") { "App $id's sign-in couldn't be checked: kept (${e.message})" }
            false
        }
    }

    /** The keys this app opens [drive] with, when it's one of its own. */
    internal fun keysFor(drive: Uuid): DriveKeys? = client?.driveKeys?.takeIf { owns(drive) }

    internal fun owns(drive: Uuid) = allDrives.any { it.alias == drive }

    internal open fun close() {}
}

// odin-core's AppGrants: only whether the app is off the socket is read here.
@Serializable
internal data class AppGrantsChanged(val removed: Boolean = false)
