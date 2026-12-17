package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * Represents a WebSocket message sent to the server
 * (ported from TypeScript WebsocketCommand interface)
 */
@Serializable
data class WebsocketCommand(
    val command: String, // TS: WebSocketCommands
    val data: String,
    // An added app's command runs as that app; null for the app the socket opened with.
    val appId: Uuid? = null,
)

internal val PING = WebsocketCommand(command = "ping", data = "ping")