package id.homebase.api.client.websockets

import id.homebase.api.youauth.DriveKeys
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveWebSocketUpsertWorker
import id.homebase.api.sync.database.DatabaseManager
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.uuid.Uuid

/** Drive file events a socket hears, written to the local index the header's own way. */
internal class DriveEvents(
    // Set once by the client the set serves (SocketAppSet.claim).
    @Volatile var label: String,
    private val credentialsManager: CredentialsManager,
    // A drive whose event couldn't be written as it came; null leaves it to the next syncAll.
    private val syncDrive: (suspend (Uuid) -> Unit)?,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
    private val scope: CoroutineScope,
    private val keysOf: (Uuid) -> DriveKeys? = { null },
    // Such a drive's files come with its first sync.
    private val waits: (Uuid) -> Boolean = { false },
) {
    @Volatile
    var closed = false
        private set

    // Each writes a burst of its drive's file events in one transaction.
    private val workers = DriveWorkers<DriveWebSocketUpsertWorker> { it.cancel() }

    /** Ends what the events started: the workers still batching them. */
    fun close() {
        closed = true
        workers.close()
    }

    /** False for what isn't a drive's file event. [secret] opens the headers the connection sent. */
    suspend fun addressed(secret: SecureByteArray, notification: ClientNotificationPayload): Boolean {
        when (notification.notificationType) {
            ClientNotificationType.fileAdded,
            ClientNotificationType.fileDeleted,
            ClientNotificationType.fileModified,
            ClientNotificationType.statisticsChanged -> fileEvent(secret, notification)

            // The statisticsChanged that comes with each carries the file's new reactionPreview.
            ClientNotificationType.reactionContentAdded,
            ClientNotificationType.reactionContentDeleted,
            ClientNotificationType.allReactionsByFileDeleted -> {}

            // The server drains the inbox before it says something arrived; the connect's catch-up covers the rest.
            ClientNotificationType.inboxItemReceived -> {}

            else -> return false
        }
        return true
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

    private suspend fun fileEvent(secret: SecureByteArray, notification: ClientNotificationPayload) {
        // A closed client's last batch: the next client's connect syncs it, not this one.
        if (closed) return
        val fileNotification =
            OdinSystemSerializer.deserialize<ClientDriveNotification>(notification.data)
        // The server names no drive only when it couldn't find one: nothing to write or sync.
        val driveId = fileNotification.targetDrive?.alias ?: return Logger.w(tag = "WebSocket") {
            "$label WSFileEvent: ${notification.notificationType} names no drive, skipped"
        }
        if (waits(driveId)) return
        val header = fileNotification.header

        // On arrival: the header's path leaves no other trace of an event that came.
        Logger.d(tag = "WebSocket") {
            "$label WSFileEvent: received ${notification.notificationType} drive=$driveId " +
                "headerPresent=${header != null}"
        }

        if (header != null) {
            val worker = getOrCreateWorker(driveId)
            // Closed while it read the credentials.
            if (closed) return
            if (worker != null) {
                try {
                    val file = keysOf(driveId)?.let { header.asHomebaseFile(secret, keys = it) } ?: header.asHomebaseFile(secret)
                    worker.submit(file)
                    return
                } catch (e: Exception) {
                    // Only the dispatch's own cancellation ends it; any other is a failed write like the rest.
                    if (e is CancellationException) currentCoroutineContext().ensureActive()
                    Logger.w(e) {
                        "$label WSPush: pure-push path failed for drive=$driveId " +
                            "(notificationType=${notification.notificationType}): ${e.message}"
                    }
                }
            }
        }

        // A closed client's write that failed as it closed: the next client's connect syncs it.
        if (closed) return
        val sync = syncDrive ?: return Logger.i(tag = "WebSocket") {
            "$label WSFileEvent: drive=$driveId not written (headerPresent=${header != null}): the next syncAll catches it up"
        }
        Logger.i(tag = "WebSocket") {
            "$label WSFileEvent: syncDrive($driveId) fallback — " +
                "notificationType=${notification.notificationType} " +
                "headerPresent=${header != null}"
        }
        try {
            sync(driveId)
        } catch (e: Exception) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            // One line, no stack: a drive unmounted while the socket still hears it fails here on every event.
            Logger.w(tag = "WebSocket") { "$label syncDrive($driveId) fallback failed: ${e.message}" }
        }
    }
}
