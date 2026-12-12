package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.DriveWebSocketUpsertWorker
import id.homebase.api.sync.database.DatabaseManager
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlin.uuid.Uuid

/** Drive file events, whichever app the server addressed them to: written to the local index, the header's own way. */
internal class DriveEvents(
    private val credentialsManager: CredentialsManager,
    private val driveSyncManager: DriveSyncManager,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
    private val scope: CoroutineScope,
) {
    @Volatile
    private var closed = false

    // Each writes a burst of its drive's file events in one transaction.
    private val workers = DriveWorkers<DriveWebSocketUpsertWorker> { it.cancel() }

    /** Ends what the events started: the workers still batching them. */
    fun close() {
        closed = true
        workers.close()
    }

    private suspend fun getOrCreateWorker(driveId: Uuid): DriveWebSocketUpsertWorker? {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return null
        return workers.of(driveId) {
            DriveWebSocketUpsertWorker(
                identityId = identityId,
                driveId = driveId,
                databaseManager = databaseManager,
                eventBus = eventBus,
                scope = scope,
            )
        }
    }

    suspend fun fileEvent(connection: SocketConnection, notification: ClientNotificationPayload) {
        // A closed client's last batch: the next client's connect syncs it, not this one.
        if (closed) return
        val fileNotification =
            OdinSystemSerializer.deserialize<ClientDriveNotification>(notification.data)
        // The server names no drive only when it couldn't find one: nothing to write or sync.
        val driveId = fileNotification.targetDrive?.alias ?: return Logger.w(tag = "WebSocket") {
            "WSFileEvent: ${notification.notificationType} names no drive, skipped"
        }
        val header = fileNotification.header

        // On arrival: the header's path leaves no other trace of an event that came.
        Logger.d(tag = "WebSocket") {
            "WSFileEvent: received ${notification.notificationType} drive=$driveId " +
                "headerPresent=${header != null}"
        }

        if (header != null) {
            val worker = getOrCreateWorker(driveId)
            // Closed while it read the credentials.
            if (closed) return
            if (worker != null) {
                try {
                    val file = header.asHomebaseFile(connection.sharedSecret)
                    worker.submit(file)
                    return
                } catch (e: Exception) {
                    Logger.w(e) {
                        "WSPush: pure-push path failed for drive=$driveId " +
                            "(notificationType=${notification.notificationType}); " +
                            "falling back to syncDrive: ${e.message}"
                    }
                }
            }
        }

        Logger.i(tag = "WebSocket") {
            "WSFileEvent: syncDrive($driveId) fallback — " +
                "notificationType=${notification.notificationType} " +
                "headerPresent=${header != null}"
        }
        try {
            driveSyncManager.syncDrive(driveId)
        } catch (e: Exception) {
            Logger.e("handleFileEvent() probably used invalid driveId $driveId Exception:$e")
        }
    }
}
