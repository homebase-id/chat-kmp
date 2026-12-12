package id.homebase.api.client.websockets

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.CoroutineScope

/**
 * One socket's apps, built by its caller and closed with the socket: the app it opens with (a role: its token opens the
 * socket and its drives go in the handshake), the apps added by their own sign-ins, and what's the socket's rather than
 * any app's: the drive events it hears, written once, and the identity's news.
 */
class SocketAppSet(
    val opener: SocketApp,
    internal val added: List<SocketApp>,
    label: String,
    credentialsManager: CredentialsManager,
    driveSyncManager: DriveSyncManager,
    eventBus: EventBus,
    databaseManager: DatabaseManager,
    scope: CoroutineScope,
    isInForeground: () -> Boolean,
) {
    init {
        require(added.all { it.session != null }) { "an added app is added by its own sign-in" }
    }

    internal val driveEvents = DriveEvents(label, credentialsManager, driveSyncManager::syncDrive, eventBus, databaseManager, scope)
    internal val identityEvents = IdentityEvents(eventBus, isInForeground)

    internal fun close() {
        driveEvents.close()
        opener.close()
        added.forEach { it.close() }
    }
}
