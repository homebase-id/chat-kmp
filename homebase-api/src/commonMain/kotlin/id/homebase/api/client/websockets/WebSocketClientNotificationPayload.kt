package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * Represents a WebSocket (encrypted) payload received from the server
 */
@Serializable
data class WebSocketClientNotificationPayload(
    val isEncrypted: Boolean,
    val payload: String,
    // On a socket that added apps, the apps the message is for; null for a message that isn't any app's.
    val appIds: List<Uuid>? = null,
)