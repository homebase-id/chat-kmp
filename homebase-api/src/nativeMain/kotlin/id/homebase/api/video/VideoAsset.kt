package id.homebase.api.video

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.isUntyped
import id.homebase.api.file.nsFileUrl
import id.homebase.api.file.plainFilePath
import id.homebase.api.file.videoContentTypeFromBytes
import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVURLAssetOverrideMIMETypeKey

// AVFoundation types a file by its extension, so a photo library export's .bin opens with no tracks.
@OptIn(ExperimentalForeignApi::class)
internal fun videoAsset(path: String): AVURLAsset {
    val options = runCatching {
        FileSystem.SYSTEM.read(plainFilePath(path).toPath()) {
            val max = FileOperationsProvider.DEFAULT_HEADER_BYTES.toLong()
            request(max)
            videoContentTypeFromBytes(readByteArray(minOf(buffer.size, max)))
        }
    }.getOrNull()?.takeUnless(::isUntyped)?.let { mapOf<Any?, Any?>(AVURLAssetOverrideMIMETypeKey to it) }
    return AVURLAsset.URLAssetWithURL(nsFileUrl(path), options)
}
