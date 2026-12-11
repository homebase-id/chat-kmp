package id.homebase.imageeditor.core.io

import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.image.ImageUtils
import id.homebase.imageeditor.core.EditorModel
import id.homebase.imageeditor.core.RectF
import kotlinx.coroutines.test.runTest
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CropFinalizerAlphaTest {

    private fun png(type: Int, background: Int): ByteArray {
        val img = BufferedImage(200, 200, type)
        for (x in 0 until 200) for (y in 0 until 200) img.setRGB(x, y, if (x in 50 until 150 && y in 50 until 150) 0xFF1EA0DC.toInt() else background)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private suspend fun crop(source: ByteArray): ByteArray {
        val prep = CropPreprocessor.prepare(source) ?: error("preprocess failed")
        val model = EditorModel.create()
        model.onImageReady(prep.naturalSize)
        model.setVisibleViewPort(RectF(0f, 0f, 1000f, 1000f))
        return CropFinalizer.finalize(prep.originalBytes, model, transparent = prep.hasTransparency()).bytes
    }

    @Test
    fun aTransparentPngKeepsItsTransparencyThroughTheCrop() = runTest {
        val cropped = crop(png(BufferedImage.TYPE_INT_ARGB, background = 0))

        assertTrue(ImageUtils.hasNonOpaquePixels(cropped), "transparent corners came out opaque")
    }

    @Test
    fun aSmallTransparentHoleInALargePngKeepsItsTransparency() = runTest {
        val img = BufferedImage(4096, 4096, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 4096) for (y in 0 until 4096) {
            img.setRGB(x, y, if (x in 2006 until 2026 && y in 1034 until 1054) 0 else 0xFFFFFFFF.toInt())
        }
        val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()

        assertEquals("image/png", contentTypeFromBytes(crop(png)))
    }

    @Test
    fun anOpaqueImageIsStillCroppedToJpeg() = runTest {
        assertEquals("image/jpeg", contentTypeFromBytes(crop(png(BufferedImage.TYPE_INT_RGB, background = 0xFFFFFFFF.toInt()))))
    }

    @Test
    fun anOpaquePngWithAnAlphaChannelIsStillCroppedToJpeg() = runTest {
        assertEquals("image/jpeg", contentTypeFromBytes(crop(png(BufferedImage.TYPE_INT_ARGB, background = 0xFFFFFFFF.toInt()))))
    }
}
