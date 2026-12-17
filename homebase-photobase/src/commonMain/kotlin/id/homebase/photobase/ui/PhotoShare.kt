package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.MediaQuality
import id.homebase.api.video.playableContentType
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.deleteQuietly
import id.homebase.core.util.saveReceived
import id.homebase.core.util.stageForShare
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.upload.MediaExport
import id.homebase.upload.MetadataPolicy
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

data class ShareChoice(val quality: MediaQuality, val location: Boolean)

val DefaultShareChoice = ShareChoice(MediaQuality.HD, location = false)

/** Original's bytes exactly, Standard's and HD's estimated and never above it; null where nothing tells. */
fun PhotoGalleryItem.shareSizes(): Map<MediaQuality, Long?> {
    val original = payload.bytesWritten
    val info = payload.descriptorInfo()
    return MediaQuality.entries.associateWith { quality ->
        val estimate = when (info) {
            is DescriptorContent.VideoFile -> info.durationMs?.let { MediaExport.estimatedVideoBytes(quality, it) }
            is DescriptorContent.ImageFile -> info.pixelWidth?.let { w -> info.pixelHeight?.let { h -> MediaExport.estimatedImageBytes(quality, w, h) } }
            else -> null
        }
        if (quality == MediaQuality.ORIGINAL) original else estimate?.let { e -> original?.let { min(e, it) } ?: e }
    }
}

/** The file Share hands over, staged in `share_outbound/`; null when the server has no file for the item. */
class PhotoShareExport(private val downloads: PayloadDownloadService, private val fileOps: FileOperationsProvider) {

    suspend fun export(item: PhotoGalleryItem, choice: ShareChoice): String? {
        val payload = item.payload
        val contentType = payload.playableContentType.orEmpty()
        val source = downloads.exportOriginal(item, "share_src_") ?: return null
        var exported: MediaExport.Exported? = null
        try {
            val metadata = if (choice.location) MetadataPolicy.KEEP else MetadataPolicy.STRIP
            exported = if (payload.isVideo()) {
                val bitrate = (payload.descriptorInfo() as? DescriptorContent.VideoFile)?.videoBitrateBps?.takeIf { it > 0 }?.toInt()
                MediaExport.video(source, contentType, choice.quality, metadata, bitrate)
            } else {
                MediaExport.image(source, contentType, choice.quality, metadata, fileOps)
            }
            return fileOps.stageForShare(exported.path, "share.${extensionForContentType(exported.contentType)}", giveAway = true)
        } finally {
            // Moved when staged, so these are no-ops then; a cancelled or failed share leaves no plaintext behind.
            fileOps.deleteTempFile(source)
            exported?.path?.let { fileOps.deleteTempFile(it) }
        }
    }
}

/** [item]'s original, decrypted into a scratch file; an HLS video as one MP4, which its playable type names. Null when the server has none. */
suspend fun PayloadDownloadService.exportOriginal(item: PhotoGalleryItem, prefix: String): String? {
    val payload = item.payload
    return exportPlayable(
        item.driveId, item.fileId, payload, payload.keyHeaderIn(item.keyHeader),
        ExportDestination.Scratch(prefix, ".${extensionForContentType(payload.playableContentType.orEmpty())}"),
    )
}

/** The original, decrypted, onto the device. */
class PhotoDeviceSave(private val albumSaver: AlbumSaver, private val payloadReader: PayloadReader, private val fileOps: FileOperationsProvider) {

    suspend fun save(item: PhotoGalleryItem): AlbumSaveResult {
        var refused: AlbumSaveResult.Refused? = null
        return try {
            withContext(ioDispatcher) {
                albumSaver.saveReceived(payloadReader, fileOps, item.driveId, item.fileId, item.payload, item.payload.keyHeaderIn(item.keyHeader), item.capturedAtMs)
                    .also { refused = it as? AlbumSaveResult.Refused }
            }
        } catch (e: CancellationException) {
            // Cancelled on the way back, a refusal is dropped: its file is the decrypted original.
            refused?.let(::discard)
            throw e
        }
    }

    fun discard(refused: AlbumSaveResult.Refused) = fileOps.deleteQuietly(refused.file)
}
