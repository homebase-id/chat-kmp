package id.homebase.api.client.drives.upload

import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.LenientBase64BytesSerializer
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
data class UpdateLocalMetadataTagsOutboxRequest(
    val file: FileIdFileIdentifier,
    // Unused — the uploader pins the server's current versionTag at send time. Kept
    // because OutboxSerializer is strict and rows already queued carry it.
    val versionTag: String? = null,
    val tags: List<String>?,
    // Stable id of the target file. Lets the uploader resolve the current (possibly
    // rekeyed) fileId at send time, so an own-send pin isn't dropped when temp→server
    // rekey moves the file out from under the enqueue-time fileId. Nullable/defaulted
    // so rows enqueued before this field existed still deserialize (fileId fallback).
    val uniqueId: Uuid? = null,
)

/** [tags] go on the file with [uniqueId] once it's on [driveId], unless something wrote its local data first. */
@Serializable
data class TagUntouchedFileOutboxRequest(val driveId: Uuid, val uniqueId: Uuid, val tags: List<Uuid>)

/** [tag] goes on the file with [uniqueId] once it's on [driveId], beside whatever else its local data holds. */
@Serializable
data class TagFileOutboxRequest(val driveId: Uuid, val uniqueId: Uuid, val tag: Uuid)

@Serializable
data class UpdateLocalAppdataContentOutboxRequest(
    val driveId: Uuid,
    val fileId: Uuid,
    val versionTag: String?,
    val content: String?,
    @Serializable(with = LenientBase64BytesSerializer::class) val iv: Base64Bytes? = null
)
