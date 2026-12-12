package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.youauth.AppClient
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlin.uuid.Uuid

/** The app the socket opens with: Chat. It runs the socket's commands as itself and subscribes Chat's drives. */
class ChatSocketApp internal constructor(
    id: Uuid,
    private val allDrives: List<TargetDrive>,
    private val eventBus: EventBus,
    private val driveEvents: DriveEvents,
    private val identityEvents: IdentityEvents,
) : SocketApp(id) {
    override val commandAppId: Uuid? = null

    // Not the drives the server refused this socket: a command for one makes the server hang up.
    override val drives get() = allDrives.filter { it.alias !in excludedDriveIds }

    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    @Volatile
    var excludedDriveIds: Set<Uuid> = emptySet()
        private set

    override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean =
        when (notification.notificationType) {
            ClientNotificationType.appNotificationAdded -> true
            ClientNotificationType.authenticationError -> {
                handleAuthError(notification)
                true
            }
            else -> driveEvents.addressed(connection.sharedSecret, notification) ||
                identityEvents.addressed(notification) ||
                super.addressed(connection, notification)
        }

    // Per drive: going offline would pause every drive's sync. The drive is left out from the next connection on.
    private suspend fun handleAuthError(notification: ClientNotificationPayload) {
        if (driveEvents.closed) return
        val message = notification.data
        Logger.w("WebSocket auth error (non-fatal): [$message]")

        // "Unauthorized to read to drive [<uuid>]"
        val uuidRegex = Regex("\\[([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})]")
        val match = uuidRegex.find(message)
        if (match != null) {
            val alias = runCatching { Uuid.parse(match.groupValues[1]) }.getOrNull()
            if (alias != null) {
                excludedDriveIds = excludedDriveIds + alias
                Logger.w("Drive $alias excluded from future WebSocket subscriptions")
            }
        }

        eventBus.emit(BackendEvent.DriveAuthorizationFailed(message))
    }
}

/** The apps one socket carries, which it closes with itself: Chat, the apps the sign-in brought, and the socket's drive events. */
class SocketAppSet internal constructor(
    val own: ChatSocketApp,
    internal val added: List<AddedSocketApp>,
    private val driveEvents: DriveEvents,
) {
    internal fun close() {
        driveEvents.close()
        own.close()
        added.forEach { it.close() }
    }
}

/** Chat's socket apps for one socket. */
fun socketAppSet(
    label: String,
    chatId: Uuid,
    chatDrives: List<TargetDrive>,
    added: List<AppClient>,
    credentialsManager: CredentialsManager,
    driveSyncManager: DriveSyncManager,
    eventBus: EventBus,
    databaseManager: DatabaseManager,
    scope: CoroutineScope,
    isInForeground: () -> Boolean,
): SocketAppSet {
    val driveEvents = DriveEvents(label, credentialsManager, driveSyncManager::syncDrive, eventBus, databaseManager, scope)
    val chat = ChatSocketApp(chatId, chatDrives, eventBus, driveEvents, IdentityEvents(eventBus, isInForeground))
    return SocketAppSet(chat, added.map(::AddedSocketApp), driveEvents)
}
