package id.homebase.api.client.drives.upload

import id.homebase.api.prototype.lib.serialization.Base64ByteArraySerializer
import kotlinx.serialization.Serializable
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptedKeyHeader

@Serializable
data class FileUpdateInstructionSet(
    @Serializable(with = Base64ByteArraySerializer::class)
    val transferIv: ByteArray,

    val locale: UpdateLocale,

    val recipients: List<OdinId>,

    val manifest: UpdateManifest,

    val useAppNotification: Boolean = false,

    val appNotificationOptions: AppNotificationOptions? = null,

    /** As [TransitOptions.recipientKeyHeaders], under the IV of the update's own key header. */
    val recipientKeyHeaders: Map<OdinId, EncryptedKeyHeader>? = null,
)

/** An update of the header alone: a new transfer IV, no payload or recipient change. */
fun headerOnlyUpdate() = FileUpdateInstructionSet(
    transferIv = ByteArrayUtil.getRndByteArray(16),
    locale = UpdateLocale.Local,
    recipients = emptyList(),
    manifest = UpdateManifest.build(payloads = null, toDeletePayloads = null, thumbnails = null, generatePayloadIv = false),
)
