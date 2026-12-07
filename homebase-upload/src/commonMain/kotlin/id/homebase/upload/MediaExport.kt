package id.homebase.upload

import id.homebase.api.file.CONTENT_TYPE_MP4
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.ImageSize
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.planMediaImages
import id.homebase.api.image.ImageMetadataScrubber
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.targets
import id.homebase.api.video.toVideoQuality

/**
 * A photo or video as a file for another app, not an upload: at a quality, its metadata kept or stripped, the way an
 * upload's final image would be (UPLOADS.md section 4; THUMBNAILS.md, "Photos' Share"). A temp file the caller owns.
 */
object MediaExport {

    data class Exported(val path: String, val contentType: String)

    /** Stripping was asked for and couldn't be done (a format the scrubber can't read): nothing goes out. */
    class MetadataKept : Exception("the file's metadata can't be stripped")

    /** Standard or HD was asked for and no smaller copy could be made (an animated or undecodable image). */
    class NoSmallerCopy : Exception("no smaller copy can be made of this image")

    suspend fun image(source: String, contentType: String, quality: MediaQuality, metadata: MetadataPolicy, fileOps: FileOperationsProvider): Exported {
        val keep = metadata == MetadataPolicy.KEEP
        if (quality != MediaQuality.ORIGINAL) {
            val thumbs = UploadImages.generate(source, "export", fileOps, quality)
            val final = thumbs.finalImage ?: throw NoSmallerCopy()
            // Null when the file already fits and re-encoding wouldn't save a quarter: the file goes, as for an upload.
            UploadImages.finalImagePath(thumbs, fileOps, keepMetadataFrom = source.takeIf { keep })
                ?.let { return Exported(it, final.format.contentType) }
        }
        if (keep) return Exported(source, contentType)
        // Fails closed, unlike an upload's safety-net strip: a share promised the location stays behind.
        val stripped = when (val outcome = ImageMetadataScrubber.scrubWithOutcome(fileOps.readFileBytes(source))) {
            is ImageMetadataScrubber.Outcome.Scrubbed -> outcome.bytes
            ImageMetadataScrubber.Outcome.NothingToStrip -> return Exported(source, contentType)
            else -> throw MetadataKept()
        }
        return Exported(fileOps.writeBytesToTempFile(stripped, "export_", ".${extensionForContentType(contentType)}"), contentType)
    }

    /** One MP4. Only a transcode strips a video, so an Original is the file as it is and keeps its metadata. */
    suspend fun video(source: String, contentType: String, quality: MediaQuality, metadata: MetadataPolicy, sourceBitrateBps: Int?): Exported {
        if (quality == MediaQuality.ORIGINAL) return Exported(source, contentType)
        val mp4 = VideoCompressionService.compress(
            inputPath = source,
            onProgress = null,
            trimStartMs = null,
            trimEndMs = null,
            quality = quality.toVideoQuality(),
            keepMetadata = metadata == MetadataPolicy.KEEP,
            // So HD never outgrows a lower-bitrate source.
            sourceVideoBitrateBps = sourceBitrateBps,
        )
        return Exported(mp4, CONTENT_TYPE_MP4)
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
