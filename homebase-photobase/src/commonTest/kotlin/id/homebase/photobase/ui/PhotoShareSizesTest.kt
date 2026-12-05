package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.KeyHeader
import id.homebase.api.image.MediaQuality
import id.homebase.photobase.gallery.PhotoGalleryItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class PhotoShareSizesTest {
    private fun photo(bytes: Long?, width: Int?, height: Int?) = PhotoGalleryItem(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        capturedAtMs = 0,
        keyHeader = KeyHeader.newRandom16(),
        payload = PayloadDescriptor(
            key = "photo_main",
            contentType = "image/jpeg",
            bytesWritten = bytes,
            descriptorContent = DescriptorContentV1(
                kind = DescriptorContentV1.Kind.IMAGE, original = 1, pixelWidth = width, pixelHeight = height,
            ).encode(),
        ),
    )

    @Test
    fun originalIsExactAndTheOthersComeFromThePixelsAtTheTablesRows() {
        val sizes = photo(bytes = 6_000_000, width = 4000, height = 3000).shareSizes()
        assertEquals(6_000_000, sizes[MediaQuality.ORIGINAL])
        // 4000 px shrinks to Standard's 2048: 12 MP × 0.512² × 0.12 bytes per pixel.
        assertEquals((12_000_000 * 0.512 * 0.512 * 0.12).toLong(), sizes[MediaQuality.STANDARD])
        // Under HD's 4096, so not scaled: 12 MP × 0.25.
        assertEquals(3_000_000, sizes[MediaQuality.HD])
    }

    @Test
    fun anEstimateNeverExceedsTheOriginalAndUnknownsStayUnknown() {
        val small = photo(bytes = 1_000_000, width = 4000, height = 3000).shareSizes()
        assertEquals(1_000_000, small[MediaQuality.HD], "a re-encode isn't offered as bigger than the file")
        val blank = photo(bytes = null, width = null, height = null).shareSizes()
        assertEquals(mapOf(MediaQuality.STANDARD to null, MediaQuality.HD to null, MediaQuality.ORIGINAL to null), blank)
    }
}
