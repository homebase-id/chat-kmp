package id.homebase.api.media

import co.touchlab.kermit.Logger
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.image.ImageMetadata
import id.homebase.api.image.readImageMetadata
import id.homebase.api.video.metadataInMoov
import id.homebase.api.video.readMoov
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.UtcOffset

internal const val TAG = "MediaMetadata"

/**
 * What a photo or video file says about itself, read the same way on every platform: an image's EXIF, and the
 * location a camera recorded in an MP4 or QuickTime video (Apple's ISO 6709 key, the `©xyz` atom Android writes, or
 * the 3GPP `loci` box AVAssetWriter writes). Only the parts that hold it are read: an image's header where the
 * platform allows, a video's box headers and its `moov`, never the media.
 *
 * Null, or empty, when the file has none, can't be read or isn't a format this knows; only cancellation and errors
 * such as running out of memory are thrown. The `OrThrow` reads throw, too, when the file can't be opened or read,
 * except that Android's EXIF reader takes a read failing partway through for no metadata.
 * The web has no EXIF reader of its own: a JPEG there reads its camera fields, capture time and orientation only
 * (see [readImageMetadata]), and any other image as null.
 */
class MediaMetadataReader(private val fileOps: FileOperationsProvider) {

    suspend fun image(path: String): ImageMetadata? = softly("image metadata of $path") { imageOrThrow(path) }

    suspend fun video(path: String): VideoCaptureMetadata? = softly("video metadata of $path") { videoOrThrow(path) }

    suspend fun imageOrThrow(path: String): ImageMetadata? = readImageMetadata(path, fileOps)

    suspend fun videoOrThrow(path: String): VideoCaptureMetadata? = readMoov(fileOps, path)?.let(::metadataInMoov)

    suspend fun videoLocation(path: String): MediaLocation? = video(path)?.location
}

/** What a video's container says; Android's cameras write no offset, and make and model only on some phones. */
data class VideoCaptureMetadata(
    val location: MediaLocation? = null,
    val captureUtcOffset: UtcOffset? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensModel: String? = null,
)

/**
 * [read], or null, logged, when it throws an exception: an unreadable file has no metadata. An error such as running
 * out of memory isn't caught, so a photo that should be stripped can't go out unstripped because it was too big to read.
 */
internal inline fun <T> softly(what: String, read: () -> T?): T? = try {
    read()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(tag = TAG, throwable = e) { "No readable $what" }
    null
}
