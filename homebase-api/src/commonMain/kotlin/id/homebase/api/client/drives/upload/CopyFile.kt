package id.homebase.api.client.drives.upload

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinApiException
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** One payload of the source a server copy brings, stored under [targetPayloadKey]; [descriptorContent] replaces the source's. */
@Serializable
data class PayloadCopy(
    val sourcePayloadKey: String,
    val targetPayloadKey: String,
    val descriptorContent: String? = null,
)

/**
 * A new file on [driveId] made on the server from the stored file [sourceFileId] on [sourceDriveId] (UPLOADS.md
 * section 3.9). [keyHeader] is the source's file key with a new IV; [payloads] null copies every one under its own
 * name. [sourceToken]: another of the owner's apps' token, for a source this app may not read.
 */
data class CopyFileRequest(
    val driveId: Uuid,
    val sourceDriveId: Uuid,
    val sourceFileId: Uuid,
    val keyHeader: KeyHeader,
    val metadata: UploadFileMetadata,
    val payloads: List<PayloadCopy>? = null,
    val sourceToken: String? = null,
    val sealDescriptorContent: Boolean = false,
)

sealed interface CopyFileOutcome {
    data class Created(val result: CreateFileResult) : CopyFileOutcome

    /** A file with its uniqueId is on the drive already. */
    data object Exists : CopyFileOutcome

    /** The identity's server has no copy: an older one. */
    data object Unsupported : CopyFileOutcome

    /** The server won't copy this source (400, 403 or 410): a builder upload may still bring it. */
    data class Refused(val cause: OdinApiException) : CopyFileOutcome
}

@Serializable
internal data class CopyFileSourceBody(val driveId: Uuid, val fileId: Uuid)

@Serializable
internal data class CopyFileBody(
    val source: CopyFileSourceBody,
    val payloads: List<PayloadCopy>? = null,
    val file: UploadFileDescriptor,
    val sourceToken: String? = null,
)
