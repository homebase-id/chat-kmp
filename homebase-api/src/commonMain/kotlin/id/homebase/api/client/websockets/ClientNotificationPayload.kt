package id.homebase.api.client.websockets

import kotlinx.serialization.Serializable

@Serializable
data class ClientNotificationPayload(
    val notificationType: ClientNotificationType = ClientNotificationType.unused,
    val data: String = "",
    val stunUrls: List<String> = emptyList(),
    // The handshake's answer: this server takes AddAppTokens.
    val addsAppTokens: Boolean = false,
    // AppTokensAdded's answer, one per app asked for.
    val apps: List<AddedAppResult> = emptyList(),
)