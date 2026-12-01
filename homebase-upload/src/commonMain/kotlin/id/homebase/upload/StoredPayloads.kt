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

/**
 * [source]'s payloads as stored, still encrypted, for a new file uploaded under [source]'s key header to carry on: a
 * forward, or a share from one app into another (UPLOADS.md section 3.3). Nothing is decrypted or re-encrypted but the
 * thumbnails, which come out as stored. Null when none of the [include]d payloads could be read.
 */
suspend fun storedPayloadBundle(
    source: HomebaseFile,
    downloads: PayloadDownloadService,
    reader: PayloadReader,
    include: (PayloadDescriptor) -> Boolean = { true },
): PayloadBundle? {
    val at = PayloadLocation.Own(source.driveId, source.fileId)
    val payloads = mutableListOf<PayloadFile>()
    val thumbnails = mutableListOf<ThumbnailFile>()
    val previewThumbs = mutableListOf<EmbeddedThumb>()
    for (descriptor in source.fileMetadata.payloads.orEmpty().filter(include)) {
        val iv = descriptor.iv?.bytes ?: continue
        val stored = downloads.exportStored(source.driveId, source.fileId, descriptor.key) ?: continue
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
        val keyHeader = KeyHeader(iv = iv, aesKey = source.keyHeader.aesKey)
        descriptor.thumbnails.orEmpty().forEach { thumb ->
            val width = thumb.pixelWidth ?: return@forEach
            val height = thumb.pixelHeight ?: return@forEach
            val bytes = reader.thumb(at, descriptor.key, keyHeader, width, height, descriptor.lastModified) ?: return@forEach
            thumbnails += ThumbnailFile(pixelWidth = width, pixelHeight = height, thumbnailBytes = bytes.bytes, key = descriptor.key, contentType = bytes.contentType)
        }
    }
    return if (payloads.isEmpty()) null else PayloadBundle(payloads, thumbnails, previewThumbs)
}

/** The bundle with its stored payloads copied for one more upload: the outbox deletes an upload's files once sent. */
suspend fun PayloadBundle.withStoredCopies(fileOps: FileOperationsProvider): PayloadBundle = copy(
    payloads = payloads.map { payload ->
        if (!payload.isPreEncrypted) return@map payload
        val copy = fileOps.createOutboxStagingPath("fwd_", ".encrypted")
        fileOps.writeStream(copy, fileOps.readFileAsFlow(payload.filePath, 256 * 1024))
        payload.copy(filePath = copy)
    },
)
