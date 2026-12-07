@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.api.diagnostics

import id.homebase.api.image.ImageFormat
import id.homebase.api.image.ImageIoDecode
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SkiaPipelineBitmap
import id.homebase.api.image.UltraHdr
import id.homebase.api.image.auxiliaryGainmap
import id.homebase.api.image.planMediaImages
import id.homebase.api.image.scaleDown
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Surface
import platform.CoreFoundation.CFRelease
import kotlin.math.max
import kotlin.time.TimeSource

/**
 * The gain-map work of an HD send alone, to set beside Android's (MEDIA_BENCHMARKS.md, "The shared writer against
 * Android's encoder"): read the map, then render it with the HD final image and join the two. Null
 * for a photo without one.
 */
internal suspend fun gainmapStages(bytes: ByteArray): String? {
    val source = ImageIoDecode.open(bytes) ?: return null
    try {
        val size = ImageIoDecode.displayedSize(source) ?: return null
        val final = planMediaImages(size, MediaQuality.HD).finalImage ?: return null
        val times = linkedMapOf<String, Long>()
        val gainmap = times.stage("read") { source.auxiliaryGainmap { bytes } } ?: return null
        try {
            val map = gainmap.image.displayedSize
            // As ImagePipeline's renderedGainmap sizes it.
            val width = max(1, (map.pixelWidth * (final.width * 1.0 / size.pixelWidth)).toInt())
            val height = max(1, (map.pixelHeight * (final.height * 1.0 / size.pixelHeight)).toInt())
            val decoded = times.stage("decode") { gainmap.image.decode(max(width, height)) }
            val scaled = try {
                times.stage("scale") { scaleDown(decoded, width, height) }
            } catch (e: Throwable) {
                decoded.close()
                throw e
            }
            if (scaled !== decoded) decoded.close()
            val jpeg = scaled.use { times.stage("encode") { it.encode(ImageFormat.JPEG, final.quality) } }
            val primary = primaryJpeg(final.width, final.height, final.quality)
            times.stage("join") { UltraHdr.join(primary, jpeg, gainmap.metadata) }
            return "map ${map.pixelWidth}x${map.pixelHeight} -> ${width}x$height: " +
                times.entries.joinToString { "${it.key} ${it.value} ms" } + "; total ${times.values.sum()} ms"
        } finally {
            gainmap.close()
        }
    } finally {
        CFRelease(source)
    }
}

private inline fun <T> MutableMap<String, Long>.stage(name: String, block: () -> T): T {
    val started = TimeSource.Monotonic.markNow()
    return block().also { put(name, started.elapsedNow().inWholeMilliseconds) }
}

// Only its size matters to the join, which copies it.
private fun primaryJpeg(width: Int, height: Int, quality: Int): ByteArray {
    val surface = Surface.makeRasterN32Premul(width, height)
    try {
        return SkiaPipelineBitmap(surface.makeImageSnapshot()).use { it.encode(ImageFormat.JPEG, quality) }
    } finally {
        surface.close()
    }
}
