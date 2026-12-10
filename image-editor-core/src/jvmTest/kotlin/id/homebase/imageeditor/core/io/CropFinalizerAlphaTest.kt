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

    private fun png(transparent: Boolean): ByteArray {
        val img = BufferedImage(200, 200, if (transparent) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        for (x in 50 until 150) for (y in 50 until 150) img.setRGB(x, y, 0xFF1EA0DC.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private suspend fun crop(source: ByteArray): ByteArray {
        val prep = CropPreprocessor.prepare(source) ?: error("preprocess failed")
        val model = EditorModel.create()
        model.onImageReady(prep.naturalSize)
        model.setVisibleViewPort(RectF(0f, 0f, 1000f, 1000f))
        return CropFinalizer.finalize(prep.originalBytes, model).bytes
    }

    @Test
    fun aTransparentPngKeepsItsTransparencyThroughTheCrop() = runTest {
        val cropped = crop(png(transparent = true))

        assertTrue(ImageUtils.hasNonOpaquePixels(cropped), "transparent corners came out opaque")
    }

    @Test
    fun anOpaqueImageIsStillCroppedToJpeg() = runTest {
        assertEquals("image/jpeg", contentTypeFromBytes(crop(png(transparent = false))))
    }
}
