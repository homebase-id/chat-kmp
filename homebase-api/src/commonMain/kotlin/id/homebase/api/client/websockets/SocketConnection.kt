package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/**
 * One connection's notifications and the commands they answer with. Notifications are batched for [burstMs] and
 * dispatched in order; a command sent while handling one goes out on this connection only. [close] drops what is
 * still batched or running and sends nothing more, so a closed connection's notification can't act on the next one.
 */
internal class SocketConnection(
    parent: CoroutineScope,
    private val sendCommand: suspend (WebsocketCommand) -> Unit,
    private val burstMs: Long = NOTIFICATION_BURST_MS,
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
        if (!isOpen) return
        if (notification.notificationType == ClientNotificationType.deviceHandshakeSuccess) handshaken = true
        bufferLock.withLock { buffer += notification }
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(burstMs)
            bufferLock.withLock {
                val batch = buffer.toList()
                buffer.clear()
                if (batch.isEmpty()) return@launch
                val previous = dispatchJob
                dispatchJob = scope.launch {
                    previous?.join()
                    for (n in batch) {
                        try {
                            dispatch(this@SocketConnection, n)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e(e) { "Failed to dispatch notification type=${n.notificationType}, data=${n.data.take(200)}" }
                        }
                    }
                }
            }
        }
    }

    /** Work of this connection's, cancelled with it. */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    /** Sent on this connection; nothing once it's closed. */
    suspend fun command(command: String, data: String, appId: Uuid? = null) {
        if (!isOpen) {
            Logger.w { "Cannot send $command: its connection is closed" }
            return
        }
        sendCommand(WebsocketCommand(command = command, data = data, appId = appId))
    }

    fun close() = scope.cancel()

    companion object {
        const val NOTIFICATION_BURST_MS = 200L
    }
}
