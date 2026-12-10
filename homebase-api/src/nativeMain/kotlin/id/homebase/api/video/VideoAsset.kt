package id.homebase.api.video

import id.homebase.api.file.OCTET_STREAM
import id.homebase.api.file.nsFileUrl
import id.homebase.api.file.plainFilePath
import id.homebase.api.file.videoContentTypeFromBytes
import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVURLAssetOverrideMIMETypeKey

/**
 * The video at [path], typed by its bytes as on every other platform. AVFoundation otherwise goes by the name, and a file
 * whose extension it doesn't know (a photo library export's `.bin`) opens with no tracks.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun videoAsset(path: String): AVURLAsset {
    val type = runCatching {
        FileSystem.SYSTEM.read(plainFilePath(path).toPath()) {
            request(HEADER_BYTES)
            videoContentTypeFromBytes(readByteArray(minOf(buffer.size, HEADER_BYTES)))
        }
    }.getOrNull()?.takeIf { it != OCTET_STREAM }
    return AVURLAsset.URLAssetWithURL(nsFileUrl(path), type?.let { mapOf<Any?, Any?>(AVURLAssetOverrideMIMETypeKey to it) })
}

private const val HEADER_BYTES = 64L * 1024
