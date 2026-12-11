package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid
import kotlinx.serialization.Transient

@Serializable
data class ClientNotificationPayload(
    val notificationType: ClientNotificationType = ClientNotificationType.unused,
    val data: String = "",
    val stunUrls: List<String> = emptyList(),
    val addsAppTokens: Boolean = false,
    val apps: List<AddedAppResult> = emptyList(),
    // From the frame around it, not the payload.
    @Transient val appIds: List<Uuid>? = null,
    // Which of the client's connections it came on.
    @Transient val connection: Long = 0,
)