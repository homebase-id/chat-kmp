package id.homebase.api.image

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/** A gain map's raw 8-bit pixels, one channel or BGRA, as a platform decoder hands them over (an HEIC's auxiliary image). */
internal class GainmapPixels(val bytes: ByteArray, val width: Int, val height: Int, val rowBytes: Int, val channels: Int) {
    /**
     * An [HdrGainmap] with each value through [lut] when there is one, turned upright with the photo's EXIF
     * [orientation] (the map is stored as the sensor saw it). Null when the sizes don't add up.
     */
    fun toGainmap(metadata: GainmapMetadata, orientation: Int, lut: ByteArray?): HdrGainmap? {
        if (width <= 0 || height <= 0 || channels !in setOf(1, 4) || rowBytes < width * channels || bytes.size < rowBytes.toLong() * height) return null
        val origin = EncodedOrigin.entries.getOrNull(orientation)?.takeIf { it != EncodedOrigin.UNUSED } ?: EncodedOrigin.TOP_LEFT
        // Untagged throughout, so the values go across as data. A one-channel map stays one channel until the render.
        val type = if (channels == 1) ColorType.GRAY_8 else ColorType.RGBA_8888
        val stored = Image.makeRaster(
            ImageInfo(width, height, if (channels == 1) ColorType.GRAY_8 else ColorType.BGRA_8888, ColorAlphaType.OPAQUE, null),
            if (lut == null) bytes else throughTable(lut),
            rowBytes,
        )
        val upright = Bitmap()
        try {
            val (uprightWidth, uprightHeight) = if (origin.swapsWidthHeight()) height to width else width to height
            check(upright.allocPixels(ImageInfo(uprightWidth, uprightHeight, type, ColorAlphaType.OPAQUE, null))) { "Couldn't allocate the gain map" }
            // A quarter turn or flip lands on whole pixels, so this is a copy.
            val canvas = Canvas(upright)
            try {
                canvas.concat(origin.toMatrix(uprightWidth, uprightHeight))
                canvas.drawImage(stored, 0f, 0f)
            } finally {
                canvas.close()
            }
            upright.setImmutable()
            return HdrGainmap(GainmapBitmapSource(upright), metadata)
        } catch (e: Throwable) {
            upright.close()
            throw e
        } finally {
            stored.close()
        }
    }

    // A loop rather than Skia's table filter, which took 50 ms more on an iPhone 15 for a 12 MP map.
    private fun throughTable(lut: ByteArray): ByteArray {
        val out = bytes.copyOf()
        for (i in out.indices) {
            if (channels == 1 || i % 4 != 3) out[i] = lut[out[i].toInt() and 0xFF]
        }
        return out
    }
}

/** A gain map already upright in memory: the render reads its pixels as RGBA, with no decode. */
private class GainmapBitmapSource(private val pixels: Bitmap) : ImageSource {
    override val displayedSize get() = ImageSize(pixels.width, pixels.height)

    override fun decode(minLongEdge: Int): PipelineBitmap {
        if (pixels.colorType == ColorType.RGBA_8888) return SkiaPipelineBitmap(Image.makeFromBitmap(pixels))
        val rgba = Bitmap()
        try {
            check(rgba.allocPixels(pixels.imageInfo.withColorType(ColorType.RGBA_8888))) { "Couldn't allocate the gain map" }
            val grey = Image.makeFromBitmap(pixels)
            try {
                check(grey.readPixels(rgba, 0, 0)) { "Couldn't read the gain map" }
            } finally {
                grey.close()
            }
            rgba.setImmutable()
            return SkiaPipelineBitmap(Image.makeFromBitmap(rgba))
        } finally {
            rgba.close()
        }
    }

    override fun metadata(): ImageMetadata? = null

    override fun close() = pixels.close()
}
