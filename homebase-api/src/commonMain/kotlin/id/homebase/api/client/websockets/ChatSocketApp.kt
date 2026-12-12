package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.diagnostics.BgTrace
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.DriveWebSocketUpsertWorker
import id.homebase.api.sync.database.DatabaseManager
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/** The app the socket opened with: Chat. It runs the socket's commands as itself and consumes what the server sends it. */
internal class ChatSocketApp(
    id: Uuid,
    private val allDrives: List<TargetDrive>,
    private val credentialsManager: CredentialsManager,
    private val driveSyncManager: DriveSyncManager,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
    private val scope: CoroutineScope,
    private val isInForeground: () -> Boolean,
) : SocketApp(id) {
    override val commandAppId: Uuid? = null

    // Not the drives the server refused this socket: a command for one makes the server hang up.
    override val drives get() = allDrives.filter { it.alias !in excludedDriveIds }

    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    @Volatile
    var excludedDriveIds: Set<Uuid> = emptySet()
        private set

    @Volatile
    private var closed = false

    // One per drive, made on its first file event: each writes a burst of them in one transaction.
    private val wsUpsertWorkers = mutableMapOf<Uuid, DriveWebSocketUpsertWorker>()
    private val wsUpsertWorkersMutex = Mutex()

    override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload) =
        ownAddressed(connection, notification) || super.addressed(connection, notification)

    /** Ends what the socket's events started: the workers still batching them. */
    fun close() {
        closed = true
        // No lock: getOrCreateWorker checks closed first, so a worker made just before is in the snapshot.
        val workersSnapshot = wsUpsertWorkers.values.toList()
        wsUpsertWorkers.clear()
        workersSnapshot.forEach { it.cancel() }
    }

    // What the server addresses to Chat, or to no app: false for what Chat has no consumer for.
    private suspend fun ownAddressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
        when (notification.notificationType) {
            ClientNotificationType.fileAdded,
            ClientNotificationType.fileDeleted,
            ClientNotificationType.fileModified,
            ClientNotificationType.statisticsChanged -> handleFileEvent(connection, notification)

            // The statisticsChanged that comes with each carries the file's new reactionPreview.
            ClientNotificationType.reactionContentAdded,
            ClientNotificationType.reactionContentDeleted,
            ClientNotificationType.allReactionsByFileDeleted -> {}

            ClientNotificationType.appNotificationAdded -> {}

            ClientNotificationType.introductionsReceived -> {
                val d = OdinSystemSerializer.deserialize<IntroductionReceivedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.IntroductionsReceived(
                        introducerOdinId = d.introducerOdinId,
                        introduction = d.introduction
                    )
                )
            }

            ClientNotificationType.introductionAccepted -> {
                val d = OdinSystemSerializer.deserialize<IntroductionAcceptedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.IntroductionAccepted(
                        introducerOdinId = d.introducerOdinId,
                        recipient = d.recipient
                    )
                )
            }

            ClientNotificationType.connectionRequestReceived -> {
                val d = OdinSystemSerializer.deserialize<ConnectionRequestReceivedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestReceived(
                        sender = d.sender
                    )
                )
            }

            ClientNotificationType.connectionRequestAccepted -> {
                val d = OdinSystemSerializer.deserialize<ConnectionRequestAcceptedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(
                        acceptedBy = d.sender
                    )
                )
            }

            ClientNotificationType.connectionFinalized -> {

                val d = OdinSystemSerializer.deserialize<ConnectionRequestFinalizedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(
                        identity = d.identity
                    )
                )
            }

            ClientNotificationType.newFollower -> {
                val d = OdinSystemSerializer.deserialize<NewFollowerNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.NewFollower(
                        identity = d.sender
                    )
                )
            }


            ClientNotificationType.connectionChanged -> {
                val d = OdinSystemSerializer.deserialize<ConnectionChangedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionChanged(
                        identity = d.identity,
                        change = d.change,
                        circleId = d.circleId,
                    )
                )
            }

            ClientNotificationType.circleDefinitionChanged -> {
                val d = OdinSystemSerializer.deserialize<CircleDefinitionChangedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.CircleDefinitionChanged(
                        circleId = d.circleId,
                        change = d.change,
                    )
                )
            }

            ClientNotificationType.publicProfileContentPublished -> {
                val d = OdinSystemSerializer.deserialize<PublicProfileContentPublishedNotification>(
                    notification.data
                )
                eventBus.emit(BackendEvent.PublicProfileContentPublished(d.artifact))
            }

            ClientNotificationType.authenticationError -> handleAuthError(notification)

            ClientNotificationType.liveRelay -> handleLiveRelay(notification)

            ClientNotificationType.peerSendResult ->
                eventBus.emit(BackendEvent.PeerSendResult(OdinSystemSerializer.deserialize<PeerSendResultNotification>(notification.data)))

            else -> return false
        }
        return true
    }

    private suspend fun handleLiveRelay(notification: ClientNotificationPayload) {
        val d = OdinSystemSerializer.deserialize<LiveRelayReceivedNotification>(
            notification.data
        )
        Logger.i(tag = "LiveRelay") {
            "RECV from=${d.senderOdinId.domainName} ch=${d.channelKey} " +
                "bytes=${d.blob.length} receivedAt=${d.receivedAt}"
        }
        // Which background wakes the socket caused, as against FCM, location or a live-share send.
        if (!isInForeground()) {
            BgTrace.log(BgTrace.wake("ws-recv", "from=${d.senderOdinId.domainName} ch=${d.channelKey}"))
        }
        eventBus.emit(
            BackendEvent.LiveRelayReceived(
                senderOdinId = d.senderOdinId,
                channelKey = d.channelKey,
                blob = d.blob,
                receivedAt = d.receivedAt,
            )
        )
    }

    private suspend fun getOrCreateWorker(driveId: Uuid): DriveWebSocketUpsertWorker? {
        if (closed) return null
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return null
        return wsUpsertWorkersMutex.withLock {
            wsUpsertWorkers[driveId] ?: DriveWebSocketUpsertWorker(
                identityId = identityId,
                driveId = driveId,
                databaseManager = databaseManager,
                eventBus = eventBus,
                scope = scope,
            ).also { wsUpsertWorkers[driveId] = it }
        }
    }

    private suspend fun handleFileEvent(connection: SocketConnection, notification: ClientNotificationPayload) {
        // A closed client's last batch: the next client's connect syncs it, not this one.
        if (closed) return
        val fileNotification =
            OdinSystemSerializer.deserialize<ClientDriveNotification>(notification.data)
        val driveId = fileNotification.targetDrive!!.alias
        val header = fileNotification.header

        // On arrival: the header's path leaves no other trace of an event that came.
        Logger.d(tag = "WebSocket") {
            "WSFileEvent: received ${notification.notificationType} drive=$driveId " +
                "headerPresent=${header != null}"
        }

        if (header != null) {
            val worker = getOrCreateWorker(driveId)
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
                excludedDriveIds = excludedDriveIds + alias
                Logger.w("Drive $alias excluded from future WebSocket subscriptions")
            }
        }

        eventBus.emit(BackendEvent.DriveAuthorizationFailed(message))
    }
}
