package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject

@Serializable
data class ClientNotificationPayload(
    val notificationType: ClientNotificationType = ClientNotificationType.unused,
    val data: String = "",
    val stunUrls: List<String> = emptyList(),
    val addsAppTokens: Boolean = false,
    val apps: List<AddedAppResult> = emptyList(),
    // odin-core's AppGrants for the app that opened the socket, as sent: read by that app, so one it can't read doesn't lose the frame.
    val grants: JsonObject? = null,
    // From the frame around it, not the payload.
    @Transient val appIds: List<Uuid>? = null,
)