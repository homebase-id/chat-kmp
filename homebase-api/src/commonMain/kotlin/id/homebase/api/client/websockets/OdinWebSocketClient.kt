package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.PlatformType
import id.homebase.api.getPlatform
import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.createPlatformHttpClient
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.diagnostics.BgTrace
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.DriveWebSocketUpsertWorker
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.toBase64
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.HomebaseApp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * WebSocket client for connecting to Odin notify/ws endpoint
 */
class OdinWebSocketClient(
    private val credentialsManager: CredentialsManager,
    private val driveSyncManager: DriveSyncManager,
    private val scope: CoroutineScope,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
    private val drives: List<TargetDrive>,
    private val ownApp: HomebaseApp,
    // Other apps the socket carries too, on a server that takes them.
    private val appSessions: List<AppSession> = emptyList(),
    private val onConnected: () -> Unit = {},
    private val onDisconnected: () -> Unit = {},
    private val onConnectError: (Throwable) -> Unit = {},
) {
    /**
     * Monotonic id assigned at construction. Lets the AuthLifecycle log narrative match
     * up "WS[N] created", "WS[N] start()", "WS[N] handshake successful", "WS[N] close()",
     * "WS[N] disconnected" across a single OdinWebSocketClient instance — and notice when
     * a stale instance from a previous session is being torn down.
     */
    val instanceId: Long = nextInstanceId.incrementAndGet()

    init {
        Logger.i(tag = "WebSocket") { "WS[$instanceId] ctor (drives=${drives.size})" }
    }

    private var reconnectDelayMs = 1_000L
    private val MAX_RECONNECT_DELAY_MS = 5_000L
    private val MAX_RECONNECT_DELAY_BACKGROUND_MS = 30_000L
    @Volatile
    private var closed = false

    private val client = createPlatformHttpClient {
        // TODO: enable per-message deflate compression via WebSocketDeflateExtension once
        //  server support is confirmed (RFC 7692 / permessage-deflate).
        //  install(WebSockets) { extensions { install(WebSocketDeflateExtension) } }
        install(WebSockets)
    }

    @Volatile
    private var current: SocketConnection? = null
    private val dispatchChain = DispatchChain()

    private val chatApp = ChatSocketApp(
        ownApp.id, drives, credentialsManager, driveSyncManager, eventBus, databaseManager, scope,
        isInForeground = { isInForeground },
    )

    private val socketApps = SocketApps(chatApp, appSessions, "WS[$instanceId]")

    private val _connectionState = MutableStateFlow<WebSocketState>(WebSocketState.Disconnected)
    val connectionState: StateFlow<WebSocketState> = _connectionState.asStateFlow()

    private var connectionJob: Job? = null
    private var reconnectDelayJob: Job? = null
    private var session: DefaultClientWebSocketSession? = null

    @Volatile
    var isInForeground: Boolean = true
        set(value) {
            val previous = field
            field = value
            pingSupervisor.isInForeground = value
            if (!previous && value) {
                BgTrace.log("ws-wake bg->fg (reconnect kicked)")
                wakeForReconnect()
            }
        }

    /** The drives this socket left out after the server refused them; only a new socket subscribes them again. */
    val excludedDriveIds: Set<Uuid> get() = chatApp.excludedDriveIds

    private val pingSupervisor = WebSocketPingSupervisor(
        scope = scope,
        sessionProvider = { session },
        // A ping racing the connection's end stops with it, as the end stops the supervisor anyway.
        encrypt = { encryptData(it, (current ?: throw CancellationException("the connection closed")).sharedSecret) },
        onOnline = { handleGoingOnline() },
        onOffline = { handleDisconnected() }
    )

    private suspend fun handleDisconnected() {
        if (closed) return

        eventBus.emit(BackendEvent.ConnectionOffline)
        onDisconnected()

        connectionJob?.cancel()
        start()
    }

    private suspend fun handleGoingOnline() {
        eventBus.emit(BackendEvent.ConnectionOnline)
    }

    fun start() {
        val active = connectionJob?.isActive == true
        Logger.i(tag = "WebSocket") { "WS[$instanceId] start() (jobActive=$active)" }
        if (active) return

        connectionJob = scope.launch {
            // Logged immediately on dispatch so we can tell from logs whether
            // the connection loop ever actually ran. If "loop dispatched" never
            // appears after a "start()" log line, the coroutine was cancelled
            // before reaching its body (e.g. a refreshWsSubscription-driven
            // close() racing with construction).
            Logger.i(tag = "WebSocket") { "WS[$instanceId] connection loop dispatched" }
            while (true) {
                eventBus.tryEmit(BackendEvent.Connecting)

                try {
                    val connected = connectOnce()

                    // Only reset backoff if we actually established a connection.
                    // Early returns (e.g. no credentials) should not reset backoff.
                    if (connected) {
                        reconnectDelayMs = 1_000L
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onConnectError(e)
                    Logger.e(throwable = e, tag = "WebSocket") {
                        "WS[$instanceId] connect loop caught exception: ${e.message}"
                    }
                }

                eventBus.tryEmit(BackendEvent.ConnectionOffline)

                Logger.w(tag = "WebSocket") { "WS[$instanceId] disconnected, retrying in ${reconnectDelayMs}ms" }

                // The sleep is launched as a child of the connection job so
                // wakeForReconnect() can cancel just this delay (e.g. when the
                // app comes to the foreground) and we iterate immediately
                // instead of waiting out the backoff cap. Cancelling the
                // parent connectionJob still cascades to this child as usual.
                val sleepJob = launch { delay(withJitter(reconnectDelayMs)) }
                reconnectDelayJob = sleepJob
                try {
                    sleepJob.join()
                } finally {
                    reconnectDelayJob = null
                }
                Logger.i { "Delay completed, reconnecting..." }

                val maxDelay = if (isInForeground) MAX_RECONNECT_DELAY_MS else MAX_RECONNECT_DELAY_BACKGROUND_MS
                reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(maxDelay)
            }

        }
    }

    /**
     * Reset the reconnect backoff to the initial delay and cancel any
     * pending reconnect-sleep so the loop iterates immediately. Safe to
     * call from any thread; no-op when the client is closed or already
     * connected. Intended for foreground transitions and other "we want
     * a fresh attempt now" signals.
     */
    fun wakeForReconnect() {
        if (closed) return
        reconnectDelayMs = 1_000L
        reconnectDelayJob?.cancel()
    }

    private fun withJitter(delayMs: Long): Long {
        val jitter = (delayMs * 0.2).toLong() // ±20%
        return delayMs + (-jitter..jitter).random()
    }

    private suspend fun connectOnce(): Boolean {
        val creds = credentialsManager.getActiveCredentials()
            ?: run {
                Logger.w(tag = "WebSocket") { "WS[$instanceId] No active credentials, cannot connect" }
                return false
            }

        val identity = creds.domain

        _connectionState.value = WebSocketState.Connecting

        // Browsers always use HTTP/2 WebSocket upgrades (RFC 8441 Extended
        // CONNECT) when the server advertises h2; native engines (CIO/OkHttp/
        // Darwin) always use HTTP/1.1 GET + Upgrade. The two methods need
        // different route attributes on the server ([AcceptVerbs("GET",
        // "CONNECT")] vs [HttpGet]) and the two attribute sets each break the
        // other transport in subtle ways — so the server exposes the same
        // controller body behind two route URLs and we pick the right one per
        // platform.
        val isWasm = getPlatform().name == PlatformType.JS
        val wsRoute = if (isWasm) "ws-token-wasm" else "ws-token"
        val wsUrl = "wss://${identity}/api/v2/notify/$wsRoute"
        Logger.i(tag = "WebSocket") { "WS[$instanceId] Connecting to WebSocket at $wsUrl" }
        // #1109 baseline: greppable connect-attempt line tagged with fg/bg. A `state=bg` attempt is
        // the background-reconnect red flag #1108 targets — it should drop to ~0 once that lands.
        BgTrace.log(BgTrace.wsConnect(isInForeground, wsUrl))

        // Auth for the v2 ws-token route is carried on the WebSocket upgrade itself
        // via Sec-WebSocket-Protocol — no cookie, no Authorization header. We send
        // two subprotocol values: the application protocol (which the server must
        // echo back in the 101) and a bearer credential of the form
        // odin.bearer.<base64url(33-byte App ClientAuthToken)>.
        //
        // clientAccessToken is STANDARD base64 (see YouAuthProvider). A Sec-WebSocket-Protocol
        // value must be an RFC 7230 token, and '/' — which standard base64 emits for ~50% of
        // 33-byte tokens — is not a legal token char, so the browser's WebSocket constructor
        // throws SyntaxError before connecting (proven against Chromium). Convert to base64url
        // (no padding); the server reverses it via Base64UrlToBase64. Native engines happened to
        // tolerate standard base64, but the wire value must be base64url for the browser/wasm path.
        val bearerToken = creds.clientAccessToken.replace('+', '-').replace('/', '_').trimEnd('=')
        val bearer = "odin.bearer.$bearerToken"

        // #1921: bound the attempt up to the 101 — see withWebSocketUpgradeDeadline.
        withWebSocketUpgradeDeadline { upgraded ->
            client.webSocket(
                urlString = wsUrl,
                request = {
                    // Single comma-joined value, no whitespace. Two earlier
                    // attempts failed:
                    //   - "odin.notify.v1, $bearer" (with space) crashes the Ktor
                    //     JS engine: it splits the header on ',' and passes the
                    //     tokens to new WebSocket(url, protocols); " odin.bearer.*"
                    //     has a leading space, violates the RFC 7230 token grammar,
                    //     and the browser throws SyntaxError pre-flight.
                    //   - Two headers.append(...) calls fixes the browser but on
                    //     CIO/OkHttp emits two separate Sec-WebSocket-Protocol
                    //     header lines; ASP.NET Core's WebSocketRequestedProtocols
                    //     reads only the first and the controller sees no bearer
                    //     value → 401.
                    // The no-space single-string form is the only variant that
                    // produces one wire-format header on every engine AND parses
                    // cleanly in the browser's WebSocket constructor.
                    if(isWasm)
                    {
                        headers.append(HttpHeaders.SecWebSocketProtocol, "odin.notify.v1")
                        headers.append(HttpHeaders.SecWebSocketProtocol, bearer)
                    }
                    else {
                        headers.append(HttpHeaders.SecWebSocketProtocol, "odin.notify.v1, $bearer")
                    }
                }
            ) {
                upgraded()
                session = this
                _connectionState.value = WebSocketState.Connected

                // Verify the server committed to our application subprotocol on the 101.
                // The log line is deliberately verbose on the first connect so we can
                // confirm the engine passed our comma-separated header through intact
                // and the server negotiated the expected value.
                val negotiated = call.response.headers[HttpHeaders.SecWebSocketProtocol]
                Logger.i(tag = "WebSocket") {
                    "WS[$instanceId] negotiated Sec-WebSocket-Protocol=$negotiated"
                }
                if (negotiated?.trim() != "odin.notify.v1") {
                    Logger.w(tag = "WebSocket") {
                        "WS[$instanceId] server did not commit to odin.notify.v1 (got=$negotiated) — closing"
                    }
                    close()
                    return@webSocket
                }

                val socketToken = creds.clientAccessToken
                val secret = creds.sharedSecret
                val connection = SocketConnection(scope, secret, sendCommand = { sendOn(this, it, secret) }, dispatchChain) { on, notification ->
                    dispatchNotification(on, notification, socketToken)
                }
                current = connection
                try {
                    establishConnectionRequest(connection)
                    connection.launch {
                        delay(10_000L)
                        if (!connection.handshaken) {
                            Logger.w { "Handshake timeout — closing session to force reconnect" }
                            this@webSocket.close()
                        }
                    }

                    for (frame in incoming) {
                        when (frame) {
                            is Frame.Text -> handleTextFrame(frame, connection)
                            is Frame.Close -> {
                                Logger.i { "WebSocket closed by server" }
                                break
                            }

                            else -> {
                                // no op
                                Logger.d { "Received other frame type: ${frame.frameType}" }
                            }
                        }
                    }
                } finally {
                    connection.close()
                    if (current === connection) current = null
                    session = null // Clear session reference
                    pingSupervisor.stop()
                    if (_connectionState.value != WebSocketState.Error("Unknown error")) {
                        _connectionState.value = WebSocketState.Disconnected
                    }
                    handleDisconnected()
                    Logger.i { "WebSocket connection ended" }
                }
            }
        }
        return true
    }

    private suspend fun handleTextFrame(frame: Frame.Text, connection: SocketConnection) {
        try {
            val text = frame.readText()

            val envelope = OdinSystemSerializer.deserialize<WebSocketClientNotificationPayload>(text)
            val notification: ClientNotificationPayload? = OdinSystemSerializer
                .deserialize<ClientNotificationPayload>(decryptData(envelope, connection.sharedSecret))
                ?.copy(appIds = envelope.appIds)

            if (notification == null) {
                Logger.e { "Received null WebSocket notification payload, ignoring" }
                return
            }

            connection.receive(notification)

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e) { "Error handling WebSocket message" }
        }
    }

    private suspend fun dispatchNotification(connection: SocketConnection, notification: ClientNotificationPayload, socketToken: String) {
        when (notification.notificationType) {
            ClientNotificationType.deviceHandshakeSuccess -> {
                // A closed connection's: it would mark the client connected with no socket.
                if (!connection.isOpen) return
                if (notification.stunUrls.isNotEmpty()) {
                    eventBus.emit(BackendEvent.StunUrlsReceived(notification.stunUrls))
                }
                connection.handshakeAnswered(notification, socketApps, socketToken, alive = ::startPinging) { onHandshakeSuccess() }
            }

            ClientNotificationType.appTokensAdded -> {
                socketApps.added(connection, notification.apps)
            }

            ClientNotificationType.pong -> {
                pingSupervisor.notifyPongReceived()
            }

            ClientNotificationType.deviceConnected -> {
                // just means another device was connected
            }

            ClientNotificationType.deviceDisconnected -> {
                // just means another device was disconnected
            }

            ClientNotificationType.error -> {
                Logger.e(tag = "WebSocket") { "WS[$instanceId] server error for ${notification.appIds ?: "this app"}: ${notification.data.take(300)}" }
            }

            else -> socketApps.route(connection, notification)
        }
    }

    private fun startPinging() {
        pingSupervisor.notifySessionReconnected()
        pingSupervisor.start()
    }

    private suspend fun onHandshakeSuccess() {
        Logger.i(tag = "WebSocket") { "WS[$instanceId] handshake successful" }
        onConnected()
        eventBus.emit(BackendEvent.ConnectionOnline)
    }

    /**
     *
     * Disconnect from the WebSocket
     */
    fun disconnect() {
        current?.close()
        current = null
        closed = true
        chatApp.close()
        pingSupervisor.stop()
        session = null
        connectionJob?.cancel()
        connectionJob = null
        _connectionState.value = WebSocketState.Disconnected
        Logger.i(tag = "WebSocket") { "WS[$instanceId] disconnected" }
    }

    /**
     * Encrypts data with the shared secret
     */
    private suspend fun encryptData(message: WebsocketCommand, secret: SecureByteArray): SharedSecretEncryptedPayload =
        CryptoHelper.encryptData(OdinSystemSerializer.serialize(message), secret.unsafeBytes)

    private suspend fun decryptData(envelope: WebSocketClientNotificationPayload, secret: SecureByteArray): String {
        if (!envelope.isEncrypted) {
            return envelope.payload
        }

        val encryptedPayload =
            OdinSystemSerializer.deserialize<SharedSecretEncryptedPayload>(envelope.payload)

        val iv = encryptedPayload.iv.bytes
        val encryptedData = encryptedPayload.data.bytes
        val decryptedBytes = AesCbc.decrypt(encryptedData, secret.unsafeBytes, iv)

        return decryptedBytes.decodeToString()
    }


    private suspend fun establishConnectionRequest(connection: SocketConnection) {
        val activeDrives = chatApp.drives
        if (activeDrives.isEmpty()) {
            Logger.e("No authorized drives for WebSocket subscription")
            return
        }
        connection.send("establishConnectionRequest", EstablishConnectionRequest(drives = activeDrives))
    }

    private suspend fun sendOn(session: DefaultClientWebSocketSession, command: WebsocketCommand, secret: SecureByteArray) {
        try {
            session.send(Frame.Text(OdinSystemSerializer.serialize(encryptData(command, secret))))
            Logger.d { "Sent WebSocket command: ${command.command}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e) { "Failed to send WebSocket command: ${command.command}" }
        }
    }

    /**
     * Close the client and release resources
     */
    fun close() {
        Logger.i(tag = "WebSocket") { "WS[$instanceId] close()" }
        disconnect()
        client.close()
    }

    companion object {
        // Process-lifetime counter for instanceId. Starts at 1 on first construction.
        private val nextInstanceId = atomic(0L)
    }
}
