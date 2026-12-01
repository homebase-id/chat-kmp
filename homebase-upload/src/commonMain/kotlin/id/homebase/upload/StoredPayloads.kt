package id.homebase.upload

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.ThumbnailFile
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.file.FileOperationsProvider

/** [source]'s payloads as stored, for a file uploaded under [source]'s key header (UPLOADS.md section 3.3); null when none could be read. */
suspend fun storedPayloadBundle(
    source: HomebaseFile,
    downloads: PayloadDownloadService,
    reader: PayloadReader,
    fileOps: FileOperationsProvider,
    include: (PayloadDescriptor) -> Boolean = { true },
): PayloadBundle? {
    val at = PayloadLocation.Own(source.driveId, source.fileId)
    val payloads = mutableListOf<PayloadFile>()
    val thumbnails = mutableListOf<ThumbnailFile>()
    val previewThumbs = mutableListOf<EmbeddedThumb>()
    try {
    for (descriptor in source.fileMetadata.payloads.orEmpty().filter(include)) {
        val iv = descriptor.iv?.bytes ?: continue
        val stored = downloads.exportStored(source.driveId, source.fileId, descriptor.key, descriptor.version) ?: continue
        val preview = descriptor.previewThumbnail?.toEmbeddedThumb()
        payloads += PayloadFile(
            key = descriptor.key,
            filePath = stored,
            contentType = descriptor.contentType ?: "",
            descriptorContent = descriptor.descriptorContent,
            previewThumbnail = preview,
            isPreEncrypted = true,
            iv = iv,
            hash = descriptor.hash,
        )
        preview?.let { previewThumbs += it }
        // Decrypted here, they're encrypted again under this key and IV at upload: the same bytes as stored.
        val keyHeader = KeyHeader(iv = iv, aesKey = source.keyHeader.aesKey)
        descriptor.thumbnails.orEmpty().forEach { thumb ->
            val width = thumb.pixelWidth ?: return@forEach
            val height = thumb.pixelHeight ?: return@forEach
            val bytes = reader.thumb(at, descriptor.key, keyHeader, width, height, descriptor.lastModified) ?: return@forEach
            thumbnails += ThumbnailFile(pixelWidth = width, pixelHeight = height, thumbnailBytes = bytes.bytes, key = descriptor.key, contentType = bytes.contentType)
        }
    }
    } catch (e: Throwable) {
        payloads.forEach { runCatching { fileOps.deleteTempFile(it.filePath) } }
        throw e
    }
    return if (payloads.isEmpty()) null else PayloadBundle(payloads, thumbnails, previewThumbs)
}

/** The bundle with its stored payloads copied for one more upload: the outbox deletes an upload's files once sent. */
suspend fun PayloadBundle.withStoredCopies(fileOps: FileOperationsProvider): PayloadBundle {
    val copies = mutableListOf<String>()
    try {
        return copy(
            payloads = payloads.map { payload ->
                if (!payload.isPreEncrypted) return@map payload
                val copy = fileOps.createOutboxStagingPath("fwd_", ".encrypted").also { copies += it }
                fileOps.writeStream(copy, fileOps.readFileAsFlow(payload.filePath))
                payload.copy(filePath = copy)
            },
        )
    } catch (e: Throwable) {
        copies.forEach { runCatching { fileOps.deleteTempFile(it) } }
        throw e
    }
}

/** Deletes the stored payload files of a bundle no upload took. */
fun PayloadBundle.deleteStored(fileOps: FileOperationsProvider) {
    payloads.filter { it.isPreEncrypted }.forEach { runCatching { fileOps.deleteTempFile(it.filePath) } }
}
