package id.homebase.api.share

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId

actual object NotificationExtensionStore {
    actual fun publishCredentials(credentials: ApiCredentials) {}
    actual fun readCredentials(): ApiCredentials? = null
    actual fun clearCredentials() {}
    actual fun publishChatDriveKeys(identity: OdinId, keys: ChatDriveKeys?) {}
    actual fun readChatDriveKeys(identity: OdinId): ChatDriveKeys? = null
    actual fun publishContentLevel(level: String) {}
    actual fun readContentLevel(): String? = null
}
