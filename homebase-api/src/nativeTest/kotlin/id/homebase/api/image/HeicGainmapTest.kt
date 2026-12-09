@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package id.homebase.api.image

import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An iPhone HEIC's gain map, which only ImageIO reads (PhotoLibraryContractTest: it goes out as Ultra HDR). */
class HeicGainmapTest {
    private val fixtures = listOf(LibraryPhoto.HEIC_APPLE_GAINMAP, LibraryPhoto.HEIC_ISO_GAINMAP)

    @Test
    fun scrubbedTheGainmapIsStillRead() = runTest {
        for (photo in fixtures) {
            val gainmap = openImageSource(ImageMetadataScrubber.scrub(photo.bytes)).use { assertNotNull(HdrGainmap.auxiliaryOf(it), "$photo: gain map after scrubbing") }
            gainmap.use { assertTrue(abs(it.metadata.hdrCapacityMax - photo.hdrStops!!) < 0.05, "$photo: headroom ${it.metadata.hdrCapacityMax}") }
        }
    }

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
