package id.homebase.core.ui.screens.profile

import id.homebase.api.image.ImageUtils
import kotlinx.coroutines.test.runTest
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class AvatarPhotoTest {

    private fun jpeg(width: Int, height: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) img.setRGB(x, y, ((x * 7) and 0xFF shl 16) or ((y * 5) and 0xFF shl 8) or ((x + y) and 0xFF))
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private fun sizeOf(bytes: ByteArray) = ImageUtils.getNaturalSize(bytes).let { it.pixelWidth to it.pixelHeight }

    @Test
    fun aLargeCropGetsTheAvatarSizesFormatAndQuality() = runTest {
        val photo = avatarPhoto(jpeg(1000, 1000))

        assertEquals("image/webp", photo.contentType)
        assertEquals(800 to 800, sizeOf(photo.content))
        val thumb = photo.thumbnails.single()
        assertEquals(listOf("avatar_thumb", "image/webp", 200, 200, 80), listOf(thumb.key, thumb.contentType, thumb.pixelWidth, thumb.pixelHeight, thumb.quality))
        assertEquals(200 to 200, sizeOf(thumb.thumbnailBytes))
        assertEquals(20 to 20, sizeOf(photo.tiny.bytes))
        assertEquals(1000 to 1000, photo.tiny.naturalPixelWidth to photo.tiny.naturalPixelHeight)
    }

    @Test
    fun aSmallCropIsNeverEnlarged() = runTest {
        val photo = avatarPhoto(jpeg(120, 90))

        assertEquals(120 to 90, sizeOf(photo.content))
        assertEquals(120 to 90, photo.thumbnails.single().let { it.pixelWidth to it.pixelHeight })
        assertEquals(20 to 15, sizeOf(photo.tiny.bytes))
        assertEquals(120 to 90, photo.tiny.naturalPixelWidth to photo.tiny.naturalPixelHeight)
    }
}
