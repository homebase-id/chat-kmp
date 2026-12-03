@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault.model

import androidx.compose.runtime.Immutable
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.withoutInternalDescriptors
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.vault.VaultUploadStatus
import id.homebase.api.file.CONTENT_TYPE_MARKDOWN
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Represents a vault file in the UI layer.
 */
@Immutable
data class VaultEntry(
    val fileId: Uuid,
    val uniqueId: Uuid,
    val driveId: Uuid,
    val fileName: String,
    val label: String? = null,
    val contentType: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val previewThumbnail: EmbeddedThumb?,
    val keyHeader: KeyHeader,
    val isEncrypted: Boolean,
    val versionTag: Uuid?,
    val uploadStatus: VaultUploadStatus? = null,
    val isPending: Boolean = false,
    val groupId: Uuid? = null,
    val payloadDescriptors: List<PayloadDescriptor> = emptyList(),
    val notes: String? = null,
    val pdfPageCount: Int? = null,
) {
    val pageCount: Int get() = pdfPageCount ?: payloadDescriptors.size.coerceAtLeast(1)
    val hasMultiplePages: Boolean get() = pageCount > 1

    val isImage: Boolean get() = contentType.startsWith("image/")

    val isVideo: Boolean get() = contentType.startsWith("video/")

    val isAudio: Boolean get() = contentType.startsWith("audio/")

    val isPdf: Boolean get() = contentType == "application/pdf"

    val isText: Boolean get() = contentType.startsWith("text/") ||
        contentType == "application/json" ||
        contentType == "application/xml" ||
        contentType == "application/x-yaml" ||
        contentType == "application/javascript" ||
        contentType == "application/x-sh"

    val isNote: Boolean get() = contentType == CONTENT_TYPE_MARKDOWN

    val noteDisplayTitle: String?
        get() = if (isNote) fileName.removeSuffix(".md").ifBlank { fileName } else null

    val notePreview: String?
        get() {
            val descriptor = payloadDescriptors.firstOrNull { it.contentType == CONTENT_TYPE_MARKDOWN }
                ?: return null
            return (descriptor.descriptorInfo() as? DescriptorContent.NoteFile)?.preview
        }

    /** The index after the highest page key; the uploader and the placeholder rows must agree on it. */
    fun nextPageIndex(): Int = (payloadDescriptors.mapNotNull { it.key.removePrefix(PAGE_KEY_PREFIX).toIntOrNull() }.maxOrNull() ?: -1) + 1

    companion object {
        private const val PAGE_KEY_PREFIX = "vlt_pg_"
        fun pageKey(index: Int): String = PAGE_KEY_PREFIX + index.toString().padStart(2, '0')
        val DEFAULT_PAYLOAD_KEY = pageKey(0)
    }
}

/**
 * Maps a [HomebaseFile] to a [VaultEntry], or returns null if the file
 * has no payloads or the content cannot be parsed.
 */
fun HomebaseFile.toVaultEntry(): VaultEntry? {
    val payloads = fileMetadata.payloads.orEmpty().withoutInternalDescriptors()
    if (payloads.isEmpty()) return null

    val contentJson = fileMetadata.appData.content ?: return null
    val vaultFileContent = try {
        OdinSystemSerializer.deserialize<VaultFileContent>(contentJson)
    } catch (e: Exception) {
        return null
    }

    val isPending = fileMetadata.localAppData?.tags
        ?.contains(ChatProtocol.isPendingSendTag) == true
    val hasPayloadData = payloads.any { (it.bytesWritten ?: 0L) > 0L }
    val isReallyUploading = isPending && !hasPayloadData

    return VaultEntry(
        fileId = fileId,
        uniqueId = fileMetadata.appData.uniqueId ?: fileId,
        driveId = driveId,
        fileName = vaultFileContent.name,
        label = vaultFileContent.label,
        contentType = payloads.first().contentType ?: "",
        sizeBytes = payloads.sumOf { it.bytesWritten ?: 0L },
        createdAt = fileMetadata.created.milliseconds,
        previewThumbnail = fileMetadata.appData.previewThumbnail,
        keyHeader = keyHeader,
        isEncrypted = serverFileIsEncrypted,
        versionTag = fileMetadata.versionTag,
        uploadStatus = if (isReallyUploading) VaultUploadStatus.Uploading(0f) else null,
        groupId = fileMetadata.appData.groupId,
        payloadDescriptors = payloads,
        notes = vaultFileContent.notes,
        pdfPageCount = vaultFileContent.pdfPageCount,
    )
}

/**
 * Builds the [HomebaseImageData] for one of this entry's image payloads, or
 * null if [descriptor] has no decodable IV (e.g. not yet uploaded).
 *
 * Single source of truth for the IV decode + [KeyHeader] assembly, so the grid
 * thumbnail, the press-time prefetch, and the fullscreen viewer all address the
 * same Coil / byte-cache entry (the key derives from drive/file/payload/
 * lastModified) and cannot silently drift apart.
 */
@OptIn(ExperimentalEncodingApi::class)
fun VaultEntry.imageDataFor(
    descriptor: PayloadDescriptor,
    loadFullPayload: Boolean,
    previewThumbnail: EmbeddedThumb? = null,
): HomebaseImageData? {
    val ivBytes = descriptor.iv?.bytes ?: return null
    return HomebaseImageData.from(
        driveId = driveId,
        fileId = fileId,
        descriptor = descriptor,
        previewThumbnail = previewThumbnail,
        loadFullPayload = loadFullPayload,
        isEncrypted = isEncrypted,
        keyHeader = KeyHeader(iv = ivBytes, aesKey = keyHeader.aesKey),
    )
}

/** The grid tile's server thumbnail, for the entries whose first payload carries thumbnails: images, PDFs and videos. */
fun VaultEntry.cardThumbnailData(): HomebaseImageData? {
    if (!(isImage || isPdf || isVideo)) return null
    val descriptor = payloadDescriptors.firstOrNull() ?: return null
    // A video without thumbnails has nothing to fetch; /thumb would only fail and show the error icon.
    if (isVideo && descriptor.thumbnails.isNullOrEmpty() && previewThumbnail == null) return null
    return imageDataFor(descriptor, loadFullPayload = false, previewThumbnail = previewThumbnail)
}
