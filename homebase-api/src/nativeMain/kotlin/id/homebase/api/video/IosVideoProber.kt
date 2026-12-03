package id.homebase.api.video

import id.homebase.api.file.fileUrl
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.formatDescriptions
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.CFBridgingRetain

internal actual fun platformVideoProber(): VideoProber = IosVideoProber

/** AVFoundation's headers only: no pass over the media. */
@OptIn(ExperimentalForeignApi::class)
internal object IosVideoProber : VideoProber {
    override suspend fun getDurationMs(inputPath: String): Long = withContext(Dispatchers.IO) {
        val seconds = CMTimeGetSeconds(AVURLAsset.URLAssetWithURL(fileUrl(inputPath), null).duration)
        if (seconds.isNaN() || seconds <= 0) 0L else (seconds * 1000.0).roundToLong()
    }

    override suspend fun getFfmpegVersion(): String? = null

    // AVFoundation opens MP4, MOV, M4V, 3GP and AVI; MKV and WebM it refuses.
    override fun canRead(contentType: String): Boolean =
        contentType.startsWith("video/") && AVURLAsset.isPlayableExtendedMIMEType(contentType)
}

/** The track's first format description, retained: release it with CFRelease. */
@OptIn(ExperimentalForeignApi::class)
internal fun AVAssetTrack.retainedFormat(): CMFormatDescriptionRef? = formatDescriptions.firstOrNull()?.let { CFBridgingRetain(it) }?.reinterpret()
