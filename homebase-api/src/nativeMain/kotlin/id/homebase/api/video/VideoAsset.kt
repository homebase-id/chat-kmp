package id.homebase.api.video

import co.touchlab.kermit.Logger
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.accessSecurityScope
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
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
    val named = detectContentTypeFromExtensionOrHint(path)
    val options = if (named.startsWith("video/") && AVURLAsset.isPlayableExtendedMIMEType(named)) {
        null
    } else {
        sniffedType(path)?.let { mapOf<Any?, Any?>(AVURLAssetOverrideMIMETypeKey to it) }
    }
    return AVURLAsset.URLAssetWithURL(nsFileUrl(path), options)
}

private fun sniffedType(path: String): String? {
    val closeScope = accessSecurityScope(path)
    return try {
        FileSystem.SYSTEM.read(plainFilePath(path).toPath()) {
            val max = FileOperationsProvider.DEFAULT_HEADER_BYTES.toLong()
            request(max)
            videoContentTypeFromBytes(readByteArray(minOf(buffer.size, max)))
        }.takeUnless(::isUntyped)
    } catch (e: Exception) {
        Logger.w(tag = "VideoAsset", throwable = e) { "couldn't read the header of $path" }
        null
    } finally {
        closeScope()
    }
}
