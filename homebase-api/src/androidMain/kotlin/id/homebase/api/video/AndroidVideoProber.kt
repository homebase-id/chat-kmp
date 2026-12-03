package id.homebase.api.video

import android.media.MediaMetadataRetriever
import android.net.Uri
import co.touchlab.kermit.Logger
import id.homebase.api.ActivityProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual fun platformVideoProber(): VideoProber = AndroidVideoProber

/** The platform's own retriever: headers only, no pass over the media. */
internal object AndroidVideoProber : VideoProber {
    private const val TAG = "AndroidVideoProber"

    override suspend fun getDurationMs(inputPath: String): Long = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            when (val source = inputPath.toAndroidVideoSource()) {
                is AndroidVideoSource.ContentUri -> retriever.setDataSource(ActivityProvider.requireApplicationContext(), Uri.parse(source.uriString))
                is AndroidVideoSource.Path -> retriever.setDataSource(source.path)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "getDurationMs failed for $inputPath" }
            0L
        } finally {
            retriever.release()
        }
    }

    override suspend fun getFfmpegVersion(): String? = null

    // Media3 reads MP4, MOV, MKV, WebM and AVI.
    override fun canRead(contentType: String): Boolean = contentType.startsWith("video/")
}
