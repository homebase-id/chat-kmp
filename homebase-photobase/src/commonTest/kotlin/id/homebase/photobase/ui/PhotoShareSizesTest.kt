package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.KeyHeader
import id.homebase.api.image.MediaQuality
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.upload.MediaExport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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
    fun originalIsExactAndTheOthersComeFromTheirPlannedFinalImage() {
        val sizes = photo(bytes = 6_000_000, width = 4000, height = 3000).shareSizes()
        assertEquals(6_000_000, sizes[MediaQuality.ORIGINAL])
        assertEquals(MediaExport.estimatedImageBytes(MediaQuality.STANDARD, 4000, 3000), sizes[MediaQuality.STANDARD])
        val standard = sizes.getValue(MediaQuality.STANDARD)!!
        val hd = sizes.getValue(MediaQuality.HD)!!
        assertTrue(standard in 1 until hd, "Standard ($standard) under HD ($hd)")
        assertTrue(hd <= 6_000_000)
    }

    @Test
    fun anEstimateNeverExceedsTheOriginalAndUnknownsStayUnknown() {
        val small = photo(bytes = 1_000_000, width = 4000, height = 3000).shareSizes()
        assertTrue(small.getValue(MediaQuality.HD)!! <= 1_000_000, "a re-encode isn't offered as bigger than the file")
        val blank = photo(bytes = null, width = null, height = null).shareSizes()
        assertEquals(mapOf(MediaQuality.STANDARD to null, MediaQuality.HD to null, MediaQuality.ORIGINAL to null), blank)
    }
}
