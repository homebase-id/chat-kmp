package id.homebase.api.client.drives.upload

import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import kotlinx.serialization.Serializable

/**
 * Sends a file already on the drive to [recipients]: again to one whose server refused it, or to one it wasn't sent
 * to. It goes to their drive of the file's own target drive, under its own global transit id.
 */
@Serializable
data class SendFileRequest(
    val recipients: List<OdinId>,
    /** As [TransitOptions.recipientKeyHeaders]. */
    val recipientKeyHeaders: Map<OdinId, EncryptedKeyHeader>? = null,
    val useAppNotification: Boolean = false,
    val appNotificationOptions: PushNotificationOptions? = null,
)

/** Whether each recipient's send was queued; how it then went is in the file's transfer history. */
@Serializable
data class SendFileResult(val recipientStatus: Map<OdinId, TransferUploadStatus> = emptyMap())
