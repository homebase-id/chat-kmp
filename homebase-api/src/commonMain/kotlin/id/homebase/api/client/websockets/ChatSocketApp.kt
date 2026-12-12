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
    override val commandAppId: Uuid? get() = null

    // Not the drives the server refused this socket: a command for one makes the server hang up.
    override val drives get() = allDrives.filter { it.alias !in excludedDriveIds }

    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    @Volatile
    var excludedDriveIds: Set<Uuid> = emptySet()
        private set

    @Volatile
    private var closed = false

    // Per-drive WS upsert workers. Lazily created on the first file
    // event for a drive (see [getOrCreateWorker]). Each worker
    // batches incoming files into one DB transaction and emits a
    // single [BackendEvent.DataEvent.BatchReceived] per drain;
    // shape mirrors [DriveSync].
    //
    // Cleared in [close]. Mount/unmount of drives is handled
    // automatically because [AuthConnectionCoordinator.reconnectWebSocket]
    // destroys the old [OdinWebSocketClient] and creates a fresh one
    // with an empty map.
    private val wsUpsertWorkers = mutableMapOf<Uuid, DriveWebSocketUpsertWorker>()
    private val wsUpsertWorkersMutex = Mutex()

    override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload) =
        ownAddressed(connection, notification) || super.addressed(connection, notification)

    /** Ends what the socket's events started: the workers still batching them. */
    fun close() {
        closed = true
        // Snapshot-then-clear is safe without acquiring [wsUpsertWorkersMutex]:
        // [getOrCreateWorker] checks `closed` before allocating, so any
        // concurrent call after `closed = true` returns null and never
        // re-populates the map. Worst case is a worker created right
        // before `closed = true` flipped — that one ends up in the
        // snapshot and gets cancelled.
        val workersSnapshot = wsUpsertWorkers.values.toList()
        wsUpsertWorkers.clear()
        workersSnapshot.forEach { it.cancel() }
    }

    // What the server addresses to Chat, or to no app: false for what Chat has no consumer for.
    private suspend fun ownAddressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
        when (notification.notificationType) {
            ClientNotificationType.fileAdded -> {
                handleFileEvent(connection, notification)
            }

            ClientNotificationType.fileDeleted -> {
                handleFileEvent(connection, notification)
            }

            ClientNotificationType.fileModified -> {
                handleFileEvent(connection, notification)
            }

            ClientNotificationType.statisticsChanged -> {
                handleFileEvent(connection, notification)
            }

            ClientNotificationType.reactionContentAdded -> {
                handleReactionEvent(notification, false)
            }

            ClientNotificationType.reactionContentDeleted -> {
                handleReactionEvent(notification, true)
            }

            ClientNotificationType.allReactionsByFileDeleted -> {
                handleAllReactionsDeletedEvent(notification)
            }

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

            ClientNotificationType.appNotificationAdded -> {
            }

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

    /**
     * Reaction add/remove notification — no-op for every drive.
     *
     * The server fires a parallel `statisticsChanged` notification
     * carrying the updated file header (with the new
     * `reactionPreview`); that notification lands in
     * [handleFileEvent] → the per-drive pure-push worker, which
     * writes the new header to DriveMainIndex. Calling syncDrive
     * here would refetch the same data via HTTP. The per-user
     * reaction details (who reacted with which emoji, used by the
     * reaction-detail view) are fetched on-demand via
     * `getReactions()` and don't ride on this WS event at all.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun handleReactionEvent(
        notification: ClientNotificationPayload,
        isDeleted: Boolean,
    ) {
        // intentional no-op — see KDoc
    }

    /**
     * All-reactions-cleared notification — no-op for every drive,
     * same rationale as [handleReactionEvent]: the parallel
     * `statisticsChanged` for the file rewrites `reactionPreview` to
     * empty via the pure-push worker.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun handleAllReactionsDeletedEvent(notification: ClientNotificationPayload) {
        // intentional no-op — see KDoc
    }

    /**
     * Get-or-create the WS upsert worker for [driveId]. Returns null
     * when the client is closed or has no active credentials —
     * caller falls through to [DriveSyncManager.syncDrive].
     */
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

    /**
     * Dispatcher for `fileAdded` / `fileDeleted` / `fileModified` /
     * `statisticsChanged` notifications, for any drive.
     *
     * If the WS payload carries a header, decrypt it and submit to
     * the per-drive [DriveWebSocketUpsertWorker] — no HTTP
     * round-trip. The worker batches bursts of incoming files into
     * one DB transaction and emits a single
     * `BatchReceived(source = WebSocket)` event.
     *
     * Falls back to [DriveSyncManager.syncDrive] when:
     *  - the notification has no header (e.g. some
     *    `statisticsChanged` variants),
     *  - decrypt or upsert throws,
     *  - we can't get/create a worker (closed, no credentials).
     *
     * Every fallback is logged at INFO so the rate is observable in
     * production — a steady stream for any drive means the WS
     * payload is missing headers somewhere we didn't expect.
     */
    private suspend fun handleFileEvent(connection: SocketConnection, notification: ClientNotificationPayload) {
        // A closed client's last batch: the next client's connect syncs it, not this one.
        if (closed) return
        val fileNotification =
            OdinSystemSerializer.deserialize<ClientDriveNotification>(notification.data)
        val driveId = fileNotification.targetDrive!!.alias
        val header = fileNotification.header

        // Logged on ARRIVAL, before either path. The pure-push path returns early, so a working
        // push previously left no trace at all and only failures were visible — which makes
        // "did the event arrive, or was this drive never subscribed?" unanswerable from a log.
        // Answering it is the difference between debugging the server and debugging the client.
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
                    // fall through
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

    // Auth errors are per-drive, not per-connection. We intentionally do NOT emit
    // ConnectionOffline here — doing so would cascade through onDisconnected →
    // driveSyncManager.pause() and kill syncing for ALL drives, even authorized ones.
    //
    // Instead we track the rejected drive alias so establishConnectionRequest() can
    // exclude it on the next (re)connect. On the first attempt the server may still
    // close the connection after the error; in that case the normal reconnect loop
    // fires and the second attempt succeeds without the rejected drive (~1 s delay).
    // The set resets when a new OdinWebSocketClient is created: on re-auth, or when the grant check finds the drive granted again.
    //
    // We emit DriveAuthorizationFailed so the UI can offer the user a chance to
    // extend permissions via the owner console.
    private suspend fun handleAuthError(notification: ClientNotificationPayload) {
        if (closed) return
        val message = notification.data
        Logger.w("WebSocket auth error (non-fatal): [$message]")

        // Parse drive alias from server message format:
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
