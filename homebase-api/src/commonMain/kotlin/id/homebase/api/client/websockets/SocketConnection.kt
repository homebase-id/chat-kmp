package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/**
 * One per connection. What it read is still handled after it closes (an auth error, a call's signalling, a send's
 * result happen once), but its answers and its own work end with it, so none reaches the next connection.
 */
internal class SocketConnection(
    private val parent: CoroutineScope,
    private val sendCommand: suspend (WebsocketCommand) -> Unit,
    private val chain: DispatchChain = DispatchChain(),
    private val dispatch: suspend (SocketConnection, ClientNotificationPayload) -> Unit,
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val buffer = mutableListOf<ClientNotificationPayload>()
    private val bufferLock = Mutex()
    private var flushJob: Job? = null

    /** Whether the server answered the handshake: set when the answer is read, not when its batch gets to it. */
    @Volatile
    var handshaken = false
        private set

    val isOpen: Boolean get() = scope.isActive

    /** Called from the connection's one reader, in the order its frames arrive. */
    suspend fun receive(notification: ClientNotificationPayload) {
        if (notification.notificationType == ClientNotificationType.deviceHandshakeSuccess) handshaken = true
        bufferLock.withLock { buffer += notification }
        flushJob?.cancel()
        flushJob = parent.launch {
            delay(NOTIFICATION_BURST_MS)
            bufferLock.withLock {
                val batch = buffer.toList()
                buffer.clear()
                if (batch.isEmpty()) return@launch
                chain.then(parent) {
                    for (n in batch) {
                        try {
                            dispatch(this@SocketConnection, n)
                        } catch (e: Exception) {
                            // A handler's own cancellation mustn't drop the rest of the batch; the client's must.
                            if (e is CancellationException) ensureActive()
                            Logger.e(e) { "Failed to dispatch notification type=${n.notificationType}, data=${n.data.take(200)}" }
                        }
                    }
                }
            }
        }
    }

    /** Work of this connection's, cancelled with it; nothing once it's closed. */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    suspend fun command(command: String, data: String, appId: Uuid? = null) {
        if (!isOpen) {
            Logger.w { "Cannot send $command: its connection is closed" }
            return
        }
        sendCommand(WebsocketCommand(command = command, data = data, appId = appId))
    }

    suspend inline fun <reified T> send(command: String, payload: T) = command(command, OdinSystemSerializer.serialize(payload))

    suspend fun processInbox(drive: TargetDrive) = send("processInbox", ProcessInboxPayload(targetDrive = drive, batchSize = 100))

    /**
     * Finish any circle enrollments queued for [appId], or for the socket's own app without one: another app's client
     * recorded the owner's choice but could not mint grants for drives whose keys only that app holds. A no-op when
     * empty, idempotent when repeated, and a silent no-op without the permission; the queue is durable.
     */
    suspend fun processEnrollments(appId: Uuid? = null) = command("processEnrollments", "", appId)

    fun close() = scope.cancel()
}

/** One order for every connection's batches: an old connection's is never handled after a newer one's. */
internal class DispatchChain {
    private val lock = Mutex()
    private var last: Job? = null

    suspend fun then(scope: CoroutineScope, batch: suspend () -> Unit): Job = lock.withLock {
        val previous = last
        scope.launch {
            previous?.join()
            batch()
        }.also { last = it }
    }
}

/**
 * The server's handshake answer on this connection: the catch-up first, so the sync [connected] starts finds the
 * backlog on the drives, then [connected], then the other apps. Nothing once it's closed, even midway.
 */
internal suspend fun SocketConnection.handshakeAnswered(
    answer: ClientNotificationPayload,
    drives: List<TargetDrive>,
    apps: SocketApps,
    socketToken: String,
    connected: suspend () -> Unit,
) {
    if (!isOpen) return
    // The push path bypasses QueryBatch, so the server's auto-process on it never fires for an offline backlog.
    for (drive in drives) processInbox(drive)
    processEnrollments()
    if (!isOpen) return
    connected()
    apps.handshaken(this, answer, socketToken)
}

private const val NOTIFICATION_BURST_MS = 200L
