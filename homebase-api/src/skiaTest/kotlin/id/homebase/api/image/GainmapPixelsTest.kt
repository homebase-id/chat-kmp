package id.homebase.api.image

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** An HEIC's raw gain map becomes the same upright map it did through a q98 JPEG, without the JPEG. */
class GainmapPixelsTest {
    private val metadata = AppleHdrGainmap.metadata(3.0)

    @Test
    fun eachOrientationTurnsTheMapAsTheJpegRoundTripDid() {
        val (width, height, rowBytes) = Triple(64, 48, 80)
        // Brighter to the right and down, so every turn and flip gives a different picture.
        val grey = ByteArray(rowBytes * height) { i -> (20 + 150 * (i % rowBytes) / width + 80 * (i / rowBytes) / height).toByte() }
        val bgra = ByteArray(width * 4 * height) { i ->
            val pixel = i / 4
            val v = 20 + 150 * (pixel % width) / width + 80 * (pixel / width) / height
            when (i % 4) { 0 -> v / 2; 1 -> v; 2 -> 255 - v; else -> 0 }.toByte()
        }
        val lut = AppleHdrGainmap.isoValues(3.0)
        for (orientation in 1..8) {
            for ((label, pixels) in listOf("grey" to GainmapPixels(grey, width, height, rowBytes, 1), "BGRA" to GainmapPixels(bgra, width, height, width * 4, 4))) for (table in listOf(null, lut)) {
                val now = rgbaOf(assertNotNull(pixels.toGainmap(metadata, orientation, table)))
                val before = rgbaOf(jpegRoundTrip(pixels, orientation, table))
                assertEquals(before.width to before.height, now.width to now.height, "$label orientation $orientation table ${table != null}")
                val diffs = (0 until now.width * now.height * 4).filter { it % 4 != 3 }.map { abs((now.bytes[it].toInt() and 0xFF) - (before.bytes[it].toInt() and 0xFF)) }
                assertTrue(diffs.max() <= 4 && diffs.average() < 1.0, "$label orientation $orientation table ${table != null}: max ${diffs.max()}, mean ${diffs.average()}")
            }
        }
    }

    @Test
    fun everyValueGoesThroughTheTableExactly() {
        val grey = ByteArray(256) { it.toByte() }
        val lut = AppleHdrGainmap.isoValues(3.0)
        val map = rgbaOf(assertNotNull(GainmapPixels(grey, 16, 16, 16, 1).toGainmap(metadata, 1, lut)))
        for (v in 0 until 256) {
            val expected = lut[v].toInt() and 0xFF
            assertEquals(listOf(expected, expected, expected, 255), (0 until 4).map { map.bytes[v * 4 + it].toInt() and 0xFF }, "value $v")
        }
    }

    private class Rgba(val bytes: ByteArray, val width: Int, val height: Int)

    private fun rgbaOf(gainmap: HdrGainmap): Rgba = gainmap.use { map ->
        (map.image.decode(1) as SkiaPipelineBitmap).use { decoded ->
            val bitmap = Bitmap()
            try {
                bitmap.allocPixels(ImageInfo(decoded.width, decoded.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE, null))
                check(decoded.image.readPixels(bitmap, 0, 0))
                Rgba(assertNotNull(bitmap.readPixels()), decoded.width, decoded.height)
            } finally {
                bitmap.close()
            }
        }
    }

    // What toGainmap did before: the values copied in Kotlin, then a q98 JPEG tagged with the orientation.
    private fun jpegRoundTrip(pixels: GainmapPixels, orientation: Int, lut: ByteArray?): HdrGainmap {
        val table = lut ?: ByteArray(256) { it.toByte() }
        val rgba = ByteArray(pixels.width * pixels.height * 4)
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val from = y * pixels.rowBytes + x * pixels.channels
            val to = (y * pixels.width + x) * 4
            if (pixels.channels == 1) {
                rgba[to] = table[pixels.bytes[from].toInt() and 0xFF]; rgba[to + 1] = rgba[to]; rgba[to + 2] = rgba[to]
            } else {
                rgba[to] = table[pixels.bytes[from + 2].toInt() and 0xFF]
                rgba[to + 1] = table[pixels.bytes[from + 1].toInt() and 0xFF]
                rgba[to + 2] = table[pixels.bytes[from].toInt() and 0xFF]
            }
            rgba[to + 3] = -1
        }
        val image = Image.makeRaster(ImageInfo(pixels.width, pixels.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE, null), rgba, pixels.width * 4)
        val jpeg = try {
            assertNotNull(image.encodeToData(EncodedImageFormat.JPEG, 98)).bytes
        } finally {
            image.close()
        }
        val upright = if (orientation == 1) jpeg else ImageMetadataScrubber.withOrientation(jpeg, orientation)
        return HdrGainmap(openGainmapSource(upright), metadata)
    }
}
