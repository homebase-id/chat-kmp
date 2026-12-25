package id.homebase.api.client.drives.files

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** How a file's send to one recipient went: odin-core's LatestTransferStatus, sent by name. */
@Serializable(with = TransferStatusSerializer::class)
enum class TransferStatus {
    None,
    Delivered,
    RecipientIdentityReturnedAccessDenied,
    SourceFileDoesNotAllowDistribution,
    /** The recipient's server gave none of its public keys, so the file wasn't queued for them. */
    RecipientKeysUnavailable,
    RecipientServerNotResponding,
    RecipientIdentityReturnedServerError,
    /** The recipient is out of storage: still in the outbox, delivered once they have room. Waiting, not failed. */
    RecipientIdentityOutOfStorage,
    RecipientIdentityReturnedBadRequest,
    RecipientIdentityReturnedVersionTagMismatch,
    RecipientIdentityReturnedInvalidKeyHeader,
    /** The recipient's drive key changed since the sender sealed to it. */
    RecipientIdentityReturnedSealedToUnknownKey,
    /** The recipient deleted their copy, so a change to it wasn't written. */
    RecipientIdentityReturnedFileDeleted,
    UnknownServerError,
    SendingServerTooManyAttempts,
    /** A status from a newer server; like odin-core's own count, failed once the send has left the outbox. */
    Unknown;

    /** Every entry is listed, so a new one won't compile until it's decided. */
    val isFailed: Boolean
        get() = when (this) {
            RecipientIdentityReturnedAccessDenied,
            SourceFileDoesNotAllowDistribution,
            RecipientKeysUnavailable,
            RecipientServerNotResponding,
            RecipientIdentityReturnedServerError,
            RecipientIdentityReturnedBadRequest,
            RecipientIdentityReturnedVersionTagMismatch,
            RecipientIdentityReturnedInvalidKeyHeader,
            RecipientIdentityReturnedSealedToUnknownKey,
            UnknownServerError,
            SendingServerTooManyAttempts,
            Unknown -> true
            None, Delivered, RecipientIdentityOutOfStorage, RecipientIdentityReturnedFileDeleted -> false
        }
}

/** Names compared case-insensitively, as odin-core's enum converter reads them; a name this app doesn't know is [TransferStatus.Unknown]. */
internal object TransferStatusSerializer : KSerializer<TransferStatus> {
    private val names = TransferStatus.entries.map { it.name.lowercase() }
    private val byName = TransferStatus.entries.associateBy { names[it.ordinal] }

    override val descriptor = PrimitiveSerialDescriptor("id.homebase.api.client.drives.files.TransferStatus", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): TransferStatus = byName[decoder.decodeString().lowercase()] ?: TransferStatus.Unknown

    override fun serialize(encoder: Encoder, value: TransferStatus) = encoder.encodeString(names[value.ordinal])
}
