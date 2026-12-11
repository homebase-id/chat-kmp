package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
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
    private val dispatch: suspend (SocketConnection, ClientNotificationPayload) -> Unit,
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val buffer = mutableListOf<ClientNotificationPayload>()
    private val bufferLock = Mutex()
    private var flushJob: Job? = null

    // Kept apart from flushJob, whose reset must cancel only the burst's wait, never a dispatch under way.
    private var dispatchJob: Job? = null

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
                val previous = dispatchJob
                dispatchJob = parent.launch {
                    previous?.join()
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

    /**
     * Finish any circle enrollments queued for [appId], or for the socket's own app without one: another app's client
     * recorded the owner's choice but could not mint grants for drives whose keys only that app holds. A no-op when
     * empty, idempotent when repeated, and a silent no-op without the permission; the queue is durable.
     */
    suspend fun processEnrollments(appId: Uuid? = null) = command("processEnrollments", "", appId)

    fun close() = scope.cancel()
}

private const val NOTIFICATION_BURST_MS = 200L
