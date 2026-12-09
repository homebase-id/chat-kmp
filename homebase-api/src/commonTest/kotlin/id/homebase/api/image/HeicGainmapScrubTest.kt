package id.homebase.api.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HeicGainmapScrubTest {
    private val apple = LibraryPhoto.HEIC_APPLE_GAINMAP.bytes
    private val iso = LibraryPhoto.HEIC_ISO_GAINMAP.bytes

    private fun ByteArray.has(text: String) = decodeToString().contains(text)

    @Test
    fun anIphoneGainmapKeepsItsXmpAndHeadroomAndLosesWhoTookIt() {
        assertTrue(apple.has("SERIAL123") && apple.has("2026:01:02"), "the fixture identifies its taker")
        val scrubbed = assertIs<ImageMetadataScrubber.Outcome.Scrubbed>(ImageMetadataScrubber.scrubWithOutcome(apple)).bytes
        assertEquals(apple.size, scrubbed.size)
        assertFalse(scrubbed.has("SERIAL123"), "body serial")
        assertFalse(scrubbed.has("2026:01:02"), "capture time")
        assertTrue(scrubbed.has("<HDRGainMap:HDRGainMapVersion>65536</HDRGainMap:HDRGainMapVersion>"), "the gain map's XMP")
        val exif = ImageMetadataScrubber.readBlocks(scrubbed)?.exif
        assertTrue(exif != null && exif.decodeToString().contains("Apple iOS"), "the MakerNote with the headroom")
        assertEquals(null, ImageMetadataScrubber.readBlocks(scrubbed)?.xmp?.decodeToString()?.takeIf { "GPS" in it || "2026" in it })
    }

    @Test
    fun anIsoToneMapIsReadFromItsOwnItem() {
        val metadata = assertNotNull(ImageMetadataScrubber.heifToneMap(iso))
        assertTrue(kotlin.math.abs(metadata.hdrCapacityMax - LibraryPhoto.HEIC_ISO_GAINMAP.hdrStops!!) < 0.01, "headroom ${metadata.hdrCapacityMax}")
        assertEquals(null, ImageMetadataScrubber.heifToneMap(apple))
        assertEquals(metadata, ImageMetadataScrubber.heifToneMap(ImageMetadataScrubber.scrub(iso)), "scrubbing keeps it")
    }

    @Test
    fun anIsoGainmapIsInItsOwnItemAndSurvives() {
        val scrubbed = assertIs<ImageMetadataScrubber.Outcome.Scrubbed>(ImageMetadataScrubber.scrubWithOutcome(iso)).bytes
        assertFalse(scrubbed.has("SERIAL123"), "body serial")
        assertFalse(scrubbed.has("2026:01:02"), "capture time")
        val idat = "idat".encodeToByteArray()
        val tmap = (0..iso.size - 4).first { at -> idat.indices.all { iso[at + it] == idat[it] } }
        assertTrue(iso.copyOfRange(tmap, tmap + 70).contentEquals(scrubbed.copyOfRange(tmap, tmap + 70)), "the tone map is untouched")
    }
}
