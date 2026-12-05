package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.MediaQuality
import id.homebase.api.media.MediaMetadataStripper
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.toVideoQuality
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.upload.LibraryKind
import id.homebase.upload.MetadataPolicy
import id.homebase.upload.UploadOptions
import id.homebase.upload.UploadSource
import id.homebase.upload.UserUploadBuilder
import kotlin.math.max
import kotlin.math.min

/** How Photos' Share sends a photo or video to another app (THUMBNAILS.md, "Photos' Share"). */
data class ShareChoice(val quality: MediaQuality, val location: Boolean)

val DefaultShareChoice = ShareChoice(MediaQuality.HD, location = false)

/**
 * The bytes each choice would send: Original's exact, Standard's and HD's estimated, a photo's from its pixels at the
 * table's rows, a video's from its length at the transcode's bitrate. Null where nothing tells.
 */
fun PhotoGalleryItem.shareSizes(): Map<MediaQuality, Long?> {
    val original = payload.bytesWritten
    val estimate: (MediaQuality) -> Long? = when (val info = payload.descriptorInfo()) {
        is DescriptorContent.VideoFile -> { quality ->
            info.durationMs?.let { ms -> VideoBitsPerSecond.getValue(quality) * ms / 8_000 }
        }
        is DescriptorContent.ImageFile -> { quality ->
            val width = info.pixelWidth
            val height = info.pixelHeight
            if (width == null || height == null) null else {
                val scale = min(1.0, PhotoLongEdge.getValue(quality).toDouble() / max(width, height))
                (width * height * scale * scale * PhotoBytesPerPixel.getValue(quality)).toLong()
            }
        }
        else -> { _ -> null }
    }
    return MediaQuality.entries.associateWith { quality ->
        if (quality == MediaQuality.ORIGINAL) original else estimate(quality)?.let { e -> original?.let { min(e, it) } ?: e }
    }
}

// The table's final rows: Standard's 2048 px at q60 and HD's 4096 px at q80, about what WebP spends per pixel there.
private val PhotoLongEdge = mapOf(MediaQuality.STANDARD to 2048, MediaQuality.HD to 4096)
private val PhotoBytesPerPixel = mapOf(MediaQuality.STANDARD to 0.12, MediaQuality.HD to 0.25)

// VideoQuality's video and audio targets: Standard 2.5 Mbps + 128 kbps, HD 5 Mbps + 192 kbps.
private val VideoBitsPerSecond = mapOf(MediaQuality.STANDARD to 2_628_000L, MediaQuality.HD to 5_192_000L)

/** Makes the file Share hands over, in `share_outbound/`; null when the server has no file for the item. */
class PhotoShareExport(private val downloads: PayloadDownloadService, private val fileOps: FileOperationsProvider) {

    suspend fun export(item: PhotoGalleryItem, choice: ShareChoice): String? {
        val payload = item.payload
        val contentType = payload.contentType.orEmpty()
        val video = payload.descriptorInfo() is DescriptorContent.VideoFile || contentType.startsWith("video/")
        val suffix = ".${extensionForContentType(contentType)}"
        // An Original handed over as it is goes straight to its share path; anything else is a source to work from.
        val untouched = choice.quality == MediaQuality.ORIGINAL && (choice.location || video)
        val destination = if (untouched) ExportDestination.ShareOutbound(suffix) else ExportDestination.Scratch("share_src_", suffix)
        val source = downloads.exportPlayable(item.driveId, item.fileId, payload, payload.keyHeaderIn(item.keyHeader), destination)
            ?: return null
        if (untouched) return source
        try {
            return if (video) videoAt(source, choice) else photoAt(source, contentType, choice)
        } finally {
            fileOps.deleteTempFile(source)
        }
    }

    private suspend fun videoAt(source: String, choice: ShareChoice): String {
        val mp4 = VideoCompressionService.compress(
            inputPath = source,
            onProgress = null,
            trimStartMs = null,
            trimEndMs = null,
            quality = choice.quality.toVideoQuality(),
            keepMetadata = choice.location,
            sourceVideoBitrateBps = null,
        )
        val shared = fileOps.createShareOutboundPath(".mp4")
        if (fileOps.moveFile(mp4, shared)) return shared
        return fileOps.writeBytesToShareOutboundFile(fileOps.readFileBytes(mp4), ".mp4").also { fileOps.deleteTempFile(mp4) }
    }

    private suspend fun photoAt(source: String, contentType: String, choice: ShareChoice): String {
        val policy = if (choice.location) MetadataPolicy.KEEP else MetadataPolicy.STRIP
        if (choice.quality == MediaQuality.ORIGINAL) {
            val stripped = MediaMetadataStripper.imageBytes(fileOps.readFileBytes(source), contentType)
            return fileOps.writeBytesToShareOutboundFile(stripped, ".${extensionForContentType(contentType)}")
        }
        val rendered = UserUploadBuilder.build(
            sources = listOf(UploadSource(path = source, contentType = contentType, libraryKind = LibraryKind.IMAGE)),
            options = UploadOptions(quality = choice.quality, metadata = policy),
            fileOps = fileOps,
        ) { "share" }.payloads.first()
        try {
            val bytes = fileOps.readFileBytes(rendered.filePath)
            // The builder leaves the strip to whoever sends: here, that's this.
            val sent = if (policy == MetadataPolicy.STRIP) MediaMetadataStripper.imageBytes(bytes, rendered.contentType) else bytes
            return fileOps.writeBytesToShareOutboundFile(sent, ".${extensionForContentType(rendered.contentType)}")
        } finally {
            if (rendered.filePath != source) fileOps.deleteTempFile(rendered.filePath)
        }
    }
}
