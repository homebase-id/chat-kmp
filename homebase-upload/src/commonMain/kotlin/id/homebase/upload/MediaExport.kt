package id.homebase.upload

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.ImageSize
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.planMediaImages
import id.homebase.api.media.MediaMetadataStripper
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.targets
import id.homebase.api.video.toVideoQuality

/**
 * A photo or video as a file for another app, not an upload: at a quality, its metadata kept or stripped, the way an
 * upload's final image would be (UPLOADS.md section 4; THUMBNAILS.md, "Photos' Share"). A temp file the caller owns.
 */
object MediaExport {

    data class Exported(val path: String, val contentType: String)

    suspend fun image(source: String, contentType: String, quality: MediaQuality, metadata: MetadataPolicy, fileOps: FileOperationsProvider): Exported {
        val rendered = if (quality == MediaQuality.ORIGINAL) {
            null
        } else {
            val thumbs = UploadImages.generate(source, "export", fileOps, quality)
            UploadImages.finalImagePath(thumbs, fileOps, keepMetadataFrom = source.takeIf { metadata == MetadataPolicy.KEEP })
                ?.let { Exported(it, thumbs.finalImage!!.format.contentType) }
        }
        // A re-encode carries metadata only when it was asked to; the file itself has its own, which goes when stripped.
        if (rendered != null || metadata == MetadataPolicy.KEEP) return rendered ?: Exported(source, contentType)
        val stripped = MediaMetadataStripper.imageBytes(fileOps.readFileBytes(source), contentType)
        return Exported(fileOps.writeBytesToTempFile(stripped, "export_", ".${extensionForContentType(contentType)}"), contentType)
    }

    /** One MP4. Only a transcode strips a video, so an Original is the file as it is and keeps its metadata. */
    suspend fun video(source: String, contentType: String, quality: MediaQuality, metadata: MetadataPolicy): Exported {
        if (quality == MediaQuality.ORIGINAL) return Exported(source, contentType)
        val mp4 = VideoCompressionService.compress(
            inputPath = source,
            onProgress = null,
            trimStartMs = null,
            trimEndMs = null,
            quality = quality.toVideoQuality(),
            keepMetadata = metadata == MetadataPolicy.KEEP,
            sourceVideoBitrateBps = null,
        )
        return Exported(mp4, "video/mp4")
    }

    /** About what [image] makes of a [width]×[height] photo at Standard or HD: the planned final image's pixels. */
    fun estimatedImageBytes(quality: MediaQuality, width: Int, height: Int): Long? {
        if (quality == MediaQuality.ORIGINAL) return null
        val final = planMediaImages(ImageSize(width, height), quality).finalImage ?: return null
        return (final.width.toLong() * final.height * bytesPerPixel(final.quality)).toLong()
    }

    /** About what [video] makes of [durationMs] at Standard or HD, at the transcode's target bitrates. */
    fun estimatedVideoBytes(quality: MediaQuality, durationMs: Long): Long? {
        if (quality == MediaQuality.ORIGINAL) return null
        val targets = quality.toVideoQuality().targets()
        return (targets.videoBitrateBps.toLong() + targets.audioBitrateBps) * durationMs / 8_000
    }

    // About what WebP spends per pixel on a photo at the table's qualities: 0.12 at q60, 0.25 at q80.
    private fun bytesPerPixel(webpQuality: Int): Double = 0.12 + (webpQuality - 60).coerceAtLeast(0) * 0.0065
}
