package id.homebase.api.client.peer

import co.touchlab.kermit.Logger
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.createPlatformHttpClient
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.websockets.ClientDriveNotification
import id.homebase.api.client.websockets.ClientNotificationPayload
import id.homebase.api.client.websockets.ClientNotificationType
import id.homebase.api.client.websockets.ConnectionLoop
import id.homebase.api.client.websockets.DriveWorkers
import id.homebase.api.client.websockets.EstablishConnectionRequest
import id.homebase.api.client.websockets.PING
import id.homebase.api.client.websockets.InboxItemReceivedNotification
import id.homebase.api.client.websockets.ProcessInboxPayload
import id.homebase.api.client.websockets.WebSocketClientNotificationPayload
import id.homebase.api.client.websockets.WebSocketPingSupervisor
import id.homebase.api.client.websockets.WebSocketState
import id.homebase.api.client.websockets.WebsocketCommand
import id.homebase.api.client.websockets.withWebSocketUpgradeDeadline
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveWebSocketUpsertWorker
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.toBase64
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Establish envelope for a peer websocket — carries the guest client-auth token alongside the
 *  shared-secret-encrypted command. Mirrors the JS `EstablishConnectionOverPeer` wrapper. */
@Serializable
private data class PeerEstablishEnvelope(
    val sharedSecretEncryptedOptions: SharedSecretEncryptedPayload,
    val clientAuthToken64: String,
)

/**
 * A websocket bound to a **peer's** host (a community owner) — the live counterpart to the
 * over-peer query/upload broker paths. One instance per owner host. Mirrors the JS
 * `WebsocketProviderOverPeer.ts`:
 *
 *  1. exchange a peer token via [PeerNotificationProvider.getPeerToken] (auth token + shared secret),
 *  2. connect directly to `wss://$ownerOdinId/.../notify/peer/ws` with the token,
 *  3. `establishConnectionRequest` for the community [drives],
 *  4. decrypt incoming `fileAdded/fileModified/fileDeleted/statisticsChanged` headers with the PEER
 *     shared secret and feed them to a per-drive [DriveWebSocketUpsertWorker] keyed by the LOCAL
 *     user's identity → `BatchReceived` → the same Stream/Service pipeline own drives use.
 *
 * Reuses [DriveWebSocketUpsertWorker] and [WebSocketPingSupervisor] wholesale; only the host,
 * auth, and establish-envelope differ from [id.homebase.api.client.websockets.OdinWebSocketClient].
 */
class PeerWebSocketClient(
    private val ownerOdinId: OdinId,
    private val drives: List<TargetDrive>,
    private val credentialsManager: CredentialsManager,
    private val peerNotificationProvider: PeerNotificationProvider,
    private val scope: CoroutineScope,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
) {
    @Volatile
    private var closed = false

    private val client = createPlatformHttpClient { install(WebSockets) }

    private val workers = DriveWorkers<DriveWebSocketUpsertWorker> { it.cancel() }

    // Peer auth material (refetched on authenticationError / reconnect). null until first connect.
    private var authToken64: String? = null
    private var peerSharedSecret: ByteArray? = null

    private val _connectionState = MutableStateFlow<WebSocketState>(WebSocketState.Disconnected)
    val connectionState: StateFlow<WebSocketState> = _connectionState.asStateFlow()

    @Volatile
    private var session: DefaultClientWebSocketSession? = null

    @Volatile private var handshakeDone = false

    private val loop = ConnectionLoop(
        scope, "peer WS[$ownerOdinId]", ::connectOnce,
        onAttempt = {}, onEnd = {}, onError = {},
        maxDelayMs = { MAX_RECONNECT_DELAY_MS },
    )

    private val pingSupervisor = WebSocketPingSupervisor(
        scope = scope,
        sendPing = ::ping,
        onOnline = { },
        onOffline = {
            eventBus.emit(BackendEvent.ConnectionOffline)
            loop.hangUp(answered = true)
        },
    )

    fun start() = loop.start()

    // A failed ping is a missing pong, which the supervisor acts on; thrown, it would end the supervisor's job.
    private suspend fun ping() {
        val ss = peerSharedSecret ?: return
        try {
            session?.send(Frame.Text(OdinSystemSerializer.serialize(encryptCommand(PING, ss))))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = TAG) { "peer WS[$ownerOdinId] ping failed: ${e.message}" }
        }
    }

    // True once the peer answered the handshake.
    private suspend fun connectOnce(): Boolean {
        // Peer token (cached on the instance; refetched after an authentication error clears it).
        if (authToken64 == null || peerSharedSecret == null) {
            val token = peerNotificationProvider.getPeerToken(ownerOdinId) ?: run {
                Logger.w(tag = TAG) { "peer WS[$ownerOdinId] preauth failed — no token" }
                return false
            }
            authToken64 = token.authenticationToken64.toBase64()
            peerSharedSecret = token.sharedSecret.bytes
        }
        val token64 = authToken64 ?: return false
        val ss = peerSharedSecret ?: return false

        _connectionState.value = WebSocketState.Connecting
        val wsUrl = "wss://$ownerOdinId$PEER_WS_PATH"
        Logger.i(tag = TAG) { "peer WS[$ownerOdinId] connecting to $wsUrl (drives=${drives.size})" }

        handshakeDone = false
        try {
            // #1921: bound the attempt up to the 101 — see withWebSocketUpgradeDeadline.
            withWebSocketUpgradeDeadline { upgraded ->
                client.webSocket(
                    urlString = wsUrl,
                    request = {
                        // Guest client-auth token carried in the SUB32 header (JS parity). The exact v2 peer
                        // WS auth scheme must be confirmed against the server (see plan "Open items").
                        headers.append("SUB32", token64)
                    },
                ) {
                    upgraded()
                    session = this
                    _connectionState.value = WebSocketState.Connected
                    establishConnectionRequest(ss, token64)

                    val handshakeTimeoutJob = scope.launch {
                        delay(10_000L)
                        if (!handshakeDone) {
                            // Not close(): its Close frame would wait on a dead socket too.
                            Logger.w(tag = TAG) { "peer WS[$ownerOdinId] handshake timeout — hanging up" }
                            loop.hangUp(answered = false)
                        }
                    }

                    try {
                        for (frame in incoming) {
                            when (frame) {
                                is Frame.Text -> handleTextFrame(frame, ss)
                                is Frame.Close -> break
                                else -> Unit
                            }
                        }
                    } finally {
                        handshakeTimeoutJob.cancel()
                        session = null
                        pingSupervisor.stop()
                        if (_connectionState.value !is WebSocketState.Error) {
                            _connectionState.value = WebSocketState.Disconnected
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // A connection the peer answered that the network then cut is a drop, not a failed attempt: the backoff starts over.
            if (e is CancellationException || !handshakeDone) throw e
            Logger.w(e, tag = TAG) { "peer WS[$ownerOdinId] connection dropped: ${e.message}" }
        }
        return handshakeDone
    }

    private suspend fun handleTextFrame(frame: Frame.Text, ss: ByteArray) {
        try {
            val decryptedJson = decryptData(frame.readText(), ss)
            val notification = OdinSystemSerializer
                .deserialize<ClientNotificationPayload>(decryptedJson)
            dispatchNotification(notification, ss)
        } catch (e: Exception) {
            Logger.e(e) { "peer WS[$ownerOdinId] error handling frame" }
        }
    }

    private suspend fun dispatchNotification(notification: ClientNotificationPayload, ss: ByteArray) {
        when (notification.notificationType) {
            ClientNotificationType.deviceHandshakeSuccess -> {
                Logger.i(tag = TAG) { "peer WS[$ownerOdinId] handshake success" }
                handshakeDone = true
                pingSupervisor.notifySessionReconnected()
                pingSupervisor.start()
                eventBus.emit(BackendEvent.ConnectionOnline)
                eventBus.emit(BackendEvent.PeerOnline(ownerOdinId))
            }
            ClientNotificationType.pong -> pingSupervisor.notifyPongReceived()
            ClientNotificationType.authenticationError -> {
                Logger.w(tag = TAG) { "peer WS[$ownerOdinId] auth error — invalidating token" }
                // Drop the cached token so the next connect re-fetches it, then force a reconnect.
                authToken64 = null
                peerSharedSecret = null
                session?.close()
            }
            ClientNotificationType.inboxItemReceived -> handleProcessInbox(notification)
            ClientNotificationType.fileAdded,
            ClientNotificationType.fileDeleted,
            ClientNotificationType.fileModified,
            ClientNotificationType.statisticsChanged -> handleFileEvent(notification, ss)
            else -> Unit
        }
    }

    private suspend fun handleFileEvent(notification: ClientNotificationPayload, ss: ByteArray) {
        val fileNotification =
            OdinSystemSerializer.deserialize<ClientDriveNotification>(notification.data)
        val driveId = fileNotification.targetDrive?.alias ?: return
        val header = fileNotification.header ?: run {
            Logger.i(tag = TAG) {
                "peer WS[$ownerOdinId] file event drive=$driveId with no header " +
                    "(type=${notification.notificationType}) — next syncAll will catch up"
            }
            return
        }

        val worker = getOrCreateWorker(driveId) ?: return
        try {
            val file = header.asHomebaseFile(SecureByteArray(ss))
            worker.submit(file)
        } catch (e: Exception) {
            Logger.w(e) {
                "peer WS[$ownerOdinId] pure-push failed drive=$driveId — next syncAll will catch up"
            }
        }
    }

    private suspend fun handleProcessInbox(notification: ClientNotificationPayload) {
        val n = OdinSystemSerializer.deserialize<InboxItemReceivedNotification>(notification.data)
        notifyCommand("processInbox", ProcessInboxPayload(targetDrive = n.targetDrive, batchSize = 100))
    }

    private suspend fun getOrCreateWorker(driveId: Uuid): DriveWebSocketUpsertWorker? {
        if (closed) return null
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

    private suspend fun establishConnectionRequest(ss: ByteArray, token64: String) {
        val command = WebsocketCommand(
            command = "establishConnectionRequest",
            data = OdinSystemSerializer.serialize(EstablishConnectionRequest(drives = drives)),
        )
        val envelope = PeerEstablishEnvelope(
            sharedSecretEncryptedOptions = encryptCommand(command, ss),
            clientAuthToken64 = token64,
        )
        session?.send(Frame.Text(OdinSystemSerializer.serialize(envelope)))
    }

    private suspend fun notifyCommand(command: String, payload: Any) {
        val ss = peerSharedSecret ?: return
        val cmd = WebsocketCommand(command = command, data = OdinSystemSerializer.serialize(payload))
        val encrypted = encryptCommand(cmd, ss)
        session?.send(Frame.Text(OdinSystemSerializer.serialize(encrypted)))
    }

    private suspend fun encryptCommand(command: WebsocketCommand, ss: ByteArray): SharedSecretEncryptedPayload =
        CryptoHelper.encryptData(OdinSystemSerializer.serialize(command), ss)

    private suspend fun decryptData(text: String, ss: ByteArray): String {
        val envelope = OdinSystemSerializer.deserialize<WebSocketClientNotificationPayload>(text)
        if (!envelope.isEncrypted) return envelope.payload
        val encryptedPayload =
            OdinSystemSerializer.deserialize<SharedSecretEncryptedPayload>(envelope.payload)
        val iv = encryptedPayload.iv.bytes
        val encryptedData = encryptedPayload.data.bytes
        return AesCbc.decrypt(encryptedData, ss, iv).decodeToString()
    }

    /** Close this peer connection and release all per-drive workers. */
    fun close() {
        Logger.i(tag = TAG) { "peer WS[$ownerOdinId] close()" }
        closed = true
        pingSupervisor.stop()
        loop.stop()
        session = null
        workers.close()
        _connectionState.value = WebSocketState.Disconnected
        client.close()
    }

    companion object {
        private const val TAG = "PeerWebSocket"
        private const val MAX_RECONNECT_DELAY_MS = 30_000L

        // Direct peer-WS route on the owner's host (V2 backend spec).
        // NOTE: the V2 backend authenticates this socket IN-BAND via the first
        // `SocketAuthenticationPackage` message, NOT the SUB32 header + establish-wrapper model this
        // client currently sends. The path is correct; the handshake auth still needs to be reworked
        // to send the SocketAuthenticationPackage before live updates will connect.
        private const val PEER_WS_PATH = "/api/v2/peer/notify/ws-token"
    }
}
