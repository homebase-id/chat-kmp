package id.homebase.api.share

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import kotlin.uuid.Uuid

/**
 * The two keys that open a private Chat drive's files, for a process that must not use [ZkKeyStore]: on iOS its first
 * use in the notification extension clears the shared credentials.
 */
class ChatDriveKeys(val driveKey: ByteArray?, val writeOnlyKey: ByteArray?) : DriveKeys {
    override suspend fun openingKey(alias: Uuid): ByteArray? = driveKey.takeIf { alias == chatDrive }

    override suspend fun sealedOpeningKey(alias: Uuid): ByteArray? = writeOnlyKey.takeIf { alias == chatDrive }

    override suspend fun lockingKey(alias: Uuid): ByteArray? = error("These keys only open files")

    override suspend fun isZeroKnowledgeDrive(alias: Uuid): Boolean = openingKey(alias) != null

    private companion object {
        val chatDrive = SystemDriveConstants.chatDrive.alias
    }
}

/**
 * What a push handler outside the app process needs to show real content: the active identity's
 * credentials, its Chat drive's keys when that drive is private, and the user's notification content level.
 *
 * Contract: a read returns the last value published, or null when none was published or the
 * credentials were cleared, which clears the Chat drive's keys too; those are null for any identity but
 * their own. On iOS the values live in the App Group — credentials and keys in its keychain access
 * group — for the Notification Service Extension. Everywhere else the push is handled in
 * the app process, which already has them all, so publishing does nothing and reads return null.
 */
expect object NotificationExtensionStore {
    fun publishCredentials(credentials: ApiCredentials)
    fun readCredentials(): ApiCredentials?
    fun clearCredentials()
    fun publishChatDriveKeys(identity: OdinId, keys: ChatDriveKeys?)
    fun readChatDriveKeys(identity: OdinId): ChatDriveKeys?
    fun publishContentLevel(level: String)
    fun readContentLevel(): String?
}
