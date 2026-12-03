package id.homebase.api.video

import id.homebase.api.file.nsFileUrl
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.CoreMedia.CMTimeGetSeconds

internal actual fun platformVideoProber(): VideoProber = IosVideoProber

/** AVFoundation's headers only: no pass over the media. */
@OptIn(ExperimentalForeignApi::class)
internal object IosVideoProber : VideoProber {
    override suspend fun getDurationMs(inputPath: String): Long = withContext(Dispatchers.IO) {
        val seconds = CMTimeGetSeconds(AVURLAsset.URLAssetWithURL(nsFileUrl(inputPath), null).duration)
        if (seconds.isNaN() || seconds <= 0) 0L else (seconds * 1000.0).roundToLong()
    }

    override suspend fun getFfmpegVersion(): String? = null

    // AVFoundation opens MP4, MOV, M4V, 3GP and AVI; MKV and WebM it refuses.
    override fun canRead(contentType: String): Boolean =
        contentType.startsWith("video/") && AVURLAsset.isPlayableExtendedMIMEType(contentType)
}
