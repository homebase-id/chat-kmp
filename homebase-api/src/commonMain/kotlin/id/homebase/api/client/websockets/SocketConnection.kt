package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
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
    // The token's, which locks what goes either way on this connection.
    val sharedSecret: SecureByteArray,
    private val sendCommand: suspend SocketConnection.(WebsocketCommand) -> Unit,
    private val chain: DispatchChain,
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
        if (notification.notificationType in ANSWERS_A_START_WAITS_FOR || !isOpen) {
            // Not the reader's own work, which is cancelled with it; not kept as flushJob, which the next frame cancels.
            parent.launch { flush() }
        } else {
            flushJob = parent.launch {
                delay(NOTIFICATION_BURST_MS)
                flush()
            }
        }
    }

    private suspend fun flush() {
        bufferLock.withLock {
            val batch = buffer.toList()
            buffer.clear()
            if (batch.isEmpty()) return
            chain.then(parent) {
                for (n in batch) {
                    try {
                        dispatch(this@SocketConnection, n)
                    } catch (e: Exception) {
                        // A handler's own cancellation mustn't drop the rest of the batch; the client's must.
                        if (e is CancellationException) currentCoroutineContext().ensureActive()
                        Logger.e(e) { "Failed to dispatch notification type=${n.notificationType}, data=${n.data.take(200)}" }
                    }
                }
            }
        }
    }

    /** Work of this connection's, cancelled with it; nothing once it's closed. */
    fun launch(start: CoroutineStart = CoroutineStart.DEFAULT, block: suspend CoroutineScope.() -> Unit): Job = scope.launch(start = start, block = block)

    suspend fun command(command: String, data: String, appId: Uuid? = null) {
        if (!isOpen) {
            // Expected on every reconnect: a closed connection's leftovers have nobody to answer.
            Logger.d { "Cannot send $command: its connection is closed" }
            return
        }
        try {
            sendCommand(this, WebsocketCommand(command = command, data = data, appId = appId))
        } catch (e: CancellationException) {
            // The session going down under the send is a reconnect, not an error; the caller's own cancellation isn't.
            currentCoroutineContext().ensureActive()
            if (isOpen) throw e
            Logger.d { "Cannot send $command: its connection closed during the send" }
        }
    }

    suspend inline fun <reified T> send(command: String, payload: T, appId: Uuid? = null) =
        command(command, OdinSystemSerializer.serialize(payload), appId)

    suspend fun ping() = command(PING.command, PING.data)

    suspend fun processInbox(drive: TargetDrive, appId: Uuid) =
        send("processInbox", ProcessInboxPayload(targetDrive = drive, batchSize = 100), appId)

    // Grants another app's client couldn't mint, for drives whose keys only [appId] (or this socket's own app) holds.
    suspend fun processEnrollments(appId: Uuid? = null) = command("processEnrollments", "", appId)

    suspend fun encrypt(command: WebsocketCommand) = encryptCommand(command, sharedSecret.unsafeBytes)

    suspend fun decrypt(envelope: WebSocketClientNotificationPayload) = decryptPayload(envelope, sharedSecret.unsafeBytes)

    /** What it holds, and what it still reads, goes to the chain at once, so a newer connection's answer isn't taken before it. */
    fun close() {
        scope.cancel()
        parent.launch { flush() }
    }
}

internal suspend fun encryptCommand(command: WebsocketCommand, key: ByteArray): SharedSecretEncryptedPayload =
    CryptoHelper.encryptData(OdinSystemSerializer.serialize(command), key)

internal suspend fun decryptPayload(envelope: WebSocketClientNotificationPayload, key: ByteArray): String {
    if (!envelope.isEncrypted) return envelope.payload
    val payload = OdinSystemSerializer.deserialize<SharedSecretEncryptedPayload>(envelope.payload)
    return AesCbc.decrypt(payload.data.bytes, key, payload.iv.bytes).decodeToString()
}

/**
 * One order for every connection's batches: an old connection's is never handled after a newer one's. Taking a
 * batch doesn't suspend, so a flush cancelled once its buffer is emptied can't lose it.
 */
internal class DispatchChain {
    private val last = atomic<Job?>(null)

    fun then(scope: CoroutineScope, batch: suspend () -> Unit): Job {
        var previous: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            batch()
        }
        previous = last.getAndSet(job)
        job.start()
        return job
    }
}

/**
 * The server's handshake answer on this connection: [alive] first, so a send stalling on a dying socket is still
 * caught; the socket's own app's catch-up, so the sync [connected] starts finds the backlog on the drives, and its
 * grants, so that sync has the drive keys; then [connected] and the other apps, whose answer that sync waits for.
 * Nothing once it's closed, even midway.
 */
internal suspend fun SocketConnection.handshakeAnswered(
    answer: ClientNotificationPayload,
    router: SocketRouter,
    socketToken: String,
    alive: () -> Unit,
    connected: suspend () -> Unit,
) {
    if (!isOpen) return
    alive()
    router.opener.catchUp(this)
    if (!isOpen) return
    router.opener.granted(answer.grants)
    if (!isOpen) return
    val addsApps = router.handshaken(this, answer, socketToken)
    connected()
    addsApps?.start()
}

private const val NOTIFICATION_BURST_MS = 200L

// Not held for the burst, and dispatched with what is held before them: a burst after one mustn't hold the start back.
private val ANSWERS_A_START_WAITS_FOR = setOf(
    ClientNotificationType.deviceHandshakeSuccess,
    ClientNotificationType.appTokensAdded,
    ClientNotificationType.error,
)
