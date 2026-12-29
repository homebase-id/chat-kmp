package id.homebase.api.client.websockets

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred

/**
 * One socket's apps, built by its caller and closed with the socket: the app it opens with (a role: its token opens the
 * socket and its drives go in the handshake), the apps added by their own sign-ins, and what's the socket's rather than
 * any app's: the drive events and the identity's news, each handled once whichever apps a frame names.
 */
class SocketAppSet(
    val opener: SocketApp,
    internal val added: List<SocketApp>,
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

    @Volatile
    private var claimed = false

    // One set per client: its close ends what the set started.
    internal fun claim(label: String) {
        check(!claimed) { "a SocketAppSet serves one client" }
        claimed = true
        driveEvents.label = label
    }

    internal val driveEvents = DriveEvents(
        "WS", credentialsManager, driveSyncManager::syncDrive, eventBus, databaseManager, scope,
        keysOf = { drive -> added.firstNotNullOfOrNull { it.keysFor(drive) } },
        waits = driveSyncManager::waits,
    )
    internal val identityEvents = IdentityEvents(eventBus, isInForeground)

    // The connection's wait for its add's answer; done when there is none. [SocketRouter]'s to set.
    @Volatile
    internal var appsAnswered: Deferred<Unit> = CompletableDeferred(Unit)

    // A drive unmounted since the socket opened has nothing to sync.
    internal val syncNow: (Uuid) -> Unit = { drive -> if (drive in driveSyncManager.driveStatuses.value) driveSyncManager.syncDrive(drive) }

    /** Returns once the live connection hears the apps it adds, or won't: only then are their drives asked for what they missed. */
    suspend fun awaitApps() {
        appsAnswered.await()
    }

    internal fun close() {
        driveEvents.close()
        opener.close()
        added.forEach { it.close() }
    }
}
