package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable

@Serializable
data class ClientNotificationPayload(
    val notificationType: ClientNotificationType = ClientNotificationType.unused,
    val data: String = "",
    val stunUrls: List<String> = emptyList(),
    val addsAppTokens: Boolean = false,
    val apps: List<AddedAppResult> = emptyList(),
)