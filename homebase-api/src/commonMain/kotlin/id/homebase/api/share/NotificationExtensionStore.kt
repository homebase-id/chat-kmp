package id.homebase.api.share

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import kotlin.uuid.Uuid

/**
 * The two keys that open a private Chat drive's files, for a process that must not use [ZkKeyStore]: on iOS its first
 * use in the notification extension clears the shared credentials. Without keys it opens nothing; it never locks.
 */
class ChatDriveKeys(val driveKey: ByteArray?, val writeOnlyKey: ByteArray?) : DriveKeys {
    override suspend fun openingKey(alias: Uuid): ByteArray? = driveKey.takeIf { alias == chatDrive }

    override suspend fun sealedOpeningKey(alias: Uuid): ByteArray? = writeOnlyKey.takeIf { alias == chatDrive }

    override suspend fun lockingKey(alias: Uuid): ByteArray? = error("These keys only open files")

    override suspend fun isZeroKnowledgeDrive(alias: Uuid): Boolean = openingKey(alias) != null

    companion object {
        private val chatDrive = SystemDriveConstants.chatDrive.alias

        /** The app's own; null when the Chat drive isn't private, or this device can't open it. */
        internal fun held(): ChatDriveKeys? =
            ZkKeyStore.driveKey(chatDrive)?.let { ChatDriveKeys(it, ZkKeyStore.writeOnlyPrivateKey(chatDrive)) }
    }
}

/**
 * What a push handler outside the app process needs to show real content: the active identity's
 * credentials, its Chat drive's keys when that drive is private, and the user's notification content level.
 *
 * Contract: a read returns the last value published, or null when none was published or the
 * credentials were cleared, which clears the Chat drive's keys with them. Those keys are read back only for the
 * identity they were published for, and publishing null removes them. On iOS the values live in the App Group — credentials and keys in its keychain
 * access group — for the Notification Service Extension. Everywhere else the push is handled in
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
