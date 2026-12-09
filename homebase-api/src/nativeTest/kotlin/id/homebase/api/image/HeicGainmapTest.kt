@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package id.homebase.api.image

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ImageIO's side of an iPhone HEIC's gain map. */
class HeicGainmapTest {
    @Test
    fun aPhotoWithoutAGainmapHasNone() {
        val png = ImageUtils.encodeArgbToPng(ArgbImage(IntArray(30 * 20) { 0xFF336699.toInt() }, 30, 20))
        openImageSource(png).use { assertNull(HdrGainmap.auxiliaryOf(it)) }
    }

    @Test
    fun theSharedDecodeKeepsDisplayP3() {
        val source = assertNotNull(ImageIoDecode.open(LibraryPhoto.HEIC_APPLE_GAINMAP.bytes))
        try {
            val image = assertNotNull(ImageIoDecode.decode(source, 64))
            try {
                assertTrue(image.colorSpace?.isSRGB == false, "a Display P3 photo decodes as P3, not relabelled sRGB")
            } finally {
                image.close()
            }
        } finally {
            platform.CoreFoundation.CFRelease(source)
        }
    }
}
