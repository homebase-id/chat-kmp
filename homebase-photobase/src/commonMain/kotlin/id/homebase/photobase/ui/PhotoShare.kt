package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.MediaQuality
import id.homebase.core.util.stageForShare
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.upload.MediaExport
import id.homebase.upload.MetadataPolicy
import kotlin.math.min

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
        val contentType = payload.contentType.orEmpty()
        val ext = extensionForContentType(contentType)
        val source = downloads.exportPlayable(
            item.driveId, item.fileId, payload, payload.keyHeaderIn(item.keyHeader), ExportDestination.Scratch("share_src_", ".$ext"),
        ) ?: return null
        val metadata = if (choice.location) MetadataPolicy.KEEP else MetadataPolicy.STRIP
        val exported = try {
            if (payload.isVideo()) {
                MediaExport.video(source, contentType, choice.quality, metadata)
            } else {
                MediaExport.image(source, contentType, choice.quality, metadata, fileOps)
            }
        } catch (e: Throwable) {
            fileOps.deleteTempFile(source)
            throw e
        }
        if (exported.path != source) fileOps.deleteTempFile(source)
        return fileOps.stageForShare(exported.path, "share.${extensionForContentType(exported.contentType)}", giveAway = true)
    }
}
