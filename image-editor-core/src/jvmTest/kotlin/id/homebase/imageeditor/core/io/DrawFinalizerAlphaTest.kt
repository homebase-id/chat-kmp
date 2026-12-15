package id.homebase.imageeditor.core.io

import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.image.ImageUtils
import id.homebase.imageeditor.core.draw.BrushType
import id.homebase.imageeditor.core.draw.DrawingModel
import kotlinx.coroutines.test.runTest
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DrawFinalizerAlphaTest {

    private fun png(type: Int, background: Int): ByteArray {
        val img = BufferedImage(200, 200, type)
        for (x in 0 until 200) for (y in 0 until 200) img.setRGB(x, y, if (x in 50 until 150 && y in 50 until 150) 0xFF1EA0DC.toInt() else background)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private suspend fun draw(source: ByteArray): ByteArray {
        val prep = CropPreprocessor.prepare(source) ?: error("preprocess failed")
        val model = DrawingModel()
        model.beginStroke(BrushType.Pen, 0xFFFF0000.toInt(), 20f, -500f, 0f)
        model.extendStroke(500f, 0f)
        model.commitStroke()
        return DrawFinalizer.finalize(prep.originalBytes, prep.naturalSize, model, transparent = prep.hasTransparency()).bytes
    }

    @Test
    fun aTransparentPngKeepsItsTransparencyThroughADrawing() = runTest {
        val drawn = draw(png(BufferedImage.TYPE_INT_ARGB, background = 0))

        assertTrue(ImageUtils.hasNonOpaquePixels(drawn), "transparent corners came out opaque")
    }

    @Test
    fun anOpaqueImageIsStillDrawnToJpeg() = runTest {
        assertEquals("image/jpeg", contentTypeFromBytes(draw(png(BufferedImage.TYPE_INT_RGB, background = 0xFFFFFFFF.toInt()))))
    }
}
