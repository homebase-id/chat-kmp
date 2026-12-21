package id.homebase.api.client.drives.upload

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * What contents should be sent during transit.
 * Uses bitwise flags.
 */
@Serializable
enum class SendContents(val value: Int) {
    @SerialName("headerOnly")
    HeaderOnly(0),
    
    @SerialName("thumbnails")
    Thumbnails(1),
    
    @SerialName("payload")
    Payload(2),
    
    @SerialName("all")
    All(3); // Thumbnails | Payload

    companion object {
        fun fromInt(value: Int): SendContents {
            return entries.firstOrNull { it.value == value } ?: HeaderOnly
        }
    }
}

/**
 * Schedule options for transit.
 */
@Serializable
enum class ScheduleOptions(val value: String) {
    @SerialName("sendNowAwaitResponse")
    SendNowAwaitResponse("sendNowAwaitResponse"),
    
    @SerialName("sendAsync")
    SendLater("sendAsync");

    companion object {
        fun fromString(value: String): ScheduleOptions {
            return entries.firstOrNull { it.value == value } ?: SendLater
        }
    }
}

/**
 * Priority options for transit.
 */
@Serializable
enum class PriorityOptions(val value: Int) {
    High(1),
    Medium(2),
    Low(3);

    companion object {
        fun fromInt(value: Int): PriorityOptions {
            return entries.firstOrNull { it.value == value } ?: Medium
        }
    }
}

/**
 * Transfer upload status for tracking recipient delivery.
 */
@Serializable(with = TransferUploadStatusSerializer::class)
enum class TransferUploadStatus(val value: String) {
    Enqueued("enqueued"),
    
    EnqueuedFailed("enqueuedFailed"),
    
    DeliveredToInbox("deliveredtoinbox"),
    
    DeliveredToTargetDrive("deliveredtotargetdrive"),
    
    PendingRetry("pendingretry"),
    
    TotalRejectionClientShouldRetry("totalrejectionclientshouldretry"),
    
    FileDoesNotAllowDistribution("filedoesnotallowdistribution"),
    
    RecipientReturnedAccessDenied("recipientreturnedaccessdenied"),
    
    RecipientDoesNotHavePermissionToFileAcl("recipientdoesnothavepermissiontofileacl");

    companion object {
        fun fromString(value: String): TransferUploadStatus {
            return entries.firstOrNull { 
                it.value.equals(value, ignoreCase = true) 
            } ?: Enqueued
        }
    }
}

/** A name this app doesn't know reads as [TransferUploadStatus.Enqueued]: the upload itself was taken, and its transfer history tells how the send went. */
internal object TransferUploadStatusSerializer : KSerializer<TransferUploadStatus> {
    override val descriptor = PrimitiveSerialDescriptor("id.homebase.api.client.drives.upload.TransferUploadStatus", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): TransferUploadStatus = TransferUploadStatus.fromString(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: TransferUploadStatus) = encoder.encodeString(value.value)
}
