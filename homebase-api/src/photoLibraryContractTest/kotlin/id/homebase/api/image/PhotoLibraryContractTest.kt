package id.homebase.api.image

import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** Each phone's own decoders on the shared photo library: the other phone's photos as well as its own. */
class PhotoLibraryContractTest {

    @Test
    fun theLibraryDescribesEveryPhotoInIt() {
        assertEquals(TestPhotoFiles.names.sorted(), LibraryPhoto.entries.map { it.file }.sorted())
    }

    @Test
    fun everyPhotoIsReadWithItsSizeOrientationAndLocation() {
        for (photo in LibraryPhoto.entries) {
            assertEquals(photo.displayed, ImageUtils.getNaturalSize(photo.bytes), "$photo: displayed size")
            val metadata = readImageMetadata(photo.bytes)
            assertEquals(photo.orientation ?: 1, metadata?.orientation ?: 1, "$photo: orientation")
            assertEquals(photo.hasLocation, metadata?.latitude != null, "$photo: location")
        }
    }

    @Test
    fun everyPhotoComesOutUprightAndKeepsTheGainmapsThisPhoneReads() = runTest(timeout = 5.minutes) {
        for (photo in LibraryPhoto.entries) for (setting in MediaQuality.entries) {
            val label = "$photo $setting"
            val images = createMediaImages(photo.bytes, "k", setting, hdr = true)
            assertEquals(photo.displayed, images.displayedSize, label)
            // The final image, or at Original, where viewers never step up to the file, the largest thumbnail.
            val viewed = images.finalImage?.bytes ?: images.thumbnails.maxBy { it.pixelWidth }.thumbnailBytes
            val size = ImageUtils.getNaturalSize(viewed)
            assertEquals(photo.displayed.pixelWidth > photo.displayed.pixelHeight, size.pixelWidth > size.pixelHeight, "$label: upright, came out $size")
            for (thumb in images.thumbnails.map { it.thumbnailBytes }.filter { it !== viewed }) {
                assertNull(UltraHdr.gainmapOf(thumb), "$label: smaller thumbnails stay SDR")
            }
            val gainmap = UltraHdr.gainmapOf(viewed)
            val stops = photo.hdrStops
            if (stops == null || setting == MediaQuality.STANDARD || !ThisPhone.readsGainmapOf(photo)) {
                assertNull(gainmap, "$label: SDR")
                continue
            }
            assertNotNull(gainmap, "$label: the viewed image keeps the gain map")
            assertTrue(abs(gainmap.metadata.hdrCapacityMax - stops) < 0.05, "$label: headroom ${gainmap.metadata.hdrCapacityMax} stops, the source's $stops")
            ThisPhone.decoderSeesGainmap(viewed)?.let { assertTrue(it, "$label: this phone's own decoder finds the gain map") }
            val map = assertNotNull(ImageUtils.decodeToArgb(gainmap.jpeg), "$label: the gain map decodes")
            val (top, bottom) = map.green(map.width / 2, 1) to map.green(map.width / 2, map.height - 2)
            assertTrue(top > bottom + 100, "$label: the gain map turned upright with the photo, top $top, bottom $bottom")
        }
    }

    @Test
    fun aSidewaysHeicComesOutTurnedClockwise() = runTest {
        val images = createMediaImages(LibraryPhoto.LANDSCAPE_6_HEIC.bytes, "k", MediaQuality.HD)
        val upright = assertNotNull(ImageUtils.decodeToArgb(assertNotNull(images.finalImage).bytes))
        assertEquals(600 to 450, upright.width to upright.height)
        val flowers = upright.redness(0, 350, 150, 100)
        val trees = upright.redness(450, 0, 150, 100)
        assertTrue(flowers > trees, "red flowers bottom left ($flowers) out-red the trees top right ($trees)")
    }

    @Test
    fun scrubbedEveryPhotoLosesWhereAndWhenAndKeepsItsOrientationAndGainmap() {
        for (photo in LibraryPhoto.entries) {
            val scrubbed = ImageMetadataScrubber.scrub(photo.bytes)
            assertEquals(photo.displayed, ImageUtils.getNaturalSize(scrubbed), "$photo: displayed size")
            val metadata = readImageMetadata(scrubbed)
            assertNull(metadata?.latitude, "$photo: location")
            assertNull(metadata?.capturedAt, "$photo: capture time")
            assertEquals(photo.orientation ?: 1, metadata?.orientation ?: 1, "$photo: orientation")
            if (photo.hdrStops != null && !photo.isHeic) {
                val gainmap = assertNotNull(UltraHdr.gainmapOf(scrubbed), "$photo: gain map")
                assertTrue(abs(gainmap.metadata.hdrCapacityMax - photo.hdrStops) < 0.05, "$photo: headroom ${gainmap.metadata.hdrCapacityMax}")
            }
        }
    }

    private fun ArgbImage.green(x: Int, y: Int) = (pixels[y * width + x] shr 8) and 0xFF

    private fun ArgbImage.redness(x: Int, y: Int, w: Int, h: Int): Double {
        var red = 0L
        var green = 0L
        for (row in y until y + h) for (col in x until x + w) {
            val pixel = pixels[row * width + col]
            red += (pixel shr 16) and 0xFF
            green += (pixel shr 8) and 0xFF
        }
        return red.toDouble() / (green + 1)
    }
}
