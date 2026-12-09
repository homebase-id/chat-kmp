package id.homebase.api.image

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UltraHdrTest {
    private val metadata = GainmapMetadata(
        gainMapMin = listOf(0.0),
        gainMapMax = listOf(2.3),
        gamma = listOf(1.0),
        offsetSdr = listOf(1.0 / 64),
        offsetHdr = listOf(1.0 / 64),
        hdrCapacityMin = 0.0,
        hdrCapacityMax = 2.3,
    )

    @Test
    fun aJoinedFileGivesBackItsGainmapAndMetadata() {
        val joined = UltraHdr.join(jpeg(1, 2, 3), jpeg(9, 8), metadata)

        val gainmap = assertNotNull(UltraHdr.gainmapOf(joined))
        assertClose(metadata, gainmap.metadata)
        assertContentEquals(scan(9, 8), gainmap.jpeg.copyOfRange(gainmap.jpeg.size - scan(9, 8).size, gainmap.jpeg.size))
        // The gain map is the file's tail, right after the primary image's EOI.
        assertEquals(joined.size.toLong() - 1, UltraHdr.gainmapRange(joined)!!.last)
        assertTrue(joined.decodeToString().contains("Item:Length=\"${gainmap.jpeg.size}\""), "the directory gives the gain map's length")
    }

    @Test
    fun jfifStaysFirstAndTheMpfIndexComesBeforeTheImageTables() {
        val joined = UltraHdr.join(ImageMetadataScrubber.withOrientation(jpeg(1), 6), jpeg(2), metadata)
        assertNotNull(UltraHdr.gainmapOf(joined), "the gain map is found past the primary's own EXIF")
        val primaryEnd = UltraHdr.gainmapRange(joined)!!.first.toInt()
        val primary = joined.copyOfRange(0, primaryEnd)

        val segments = primary.segmentNames()
        assertEquals(listOf("E0", "E1", "E1", "E2", "MPF"), segments.take(5), "JFIF, the primary's EXIF, XMP, the ISO version, then the MPF index")
        assertTrue(startsWith(primary, primary.indexOfExif(), primary.size, "Exif".encodeToByteArray()), "the first APP1 is the EXIF")
        assertTrue(segments.indexOf("MPF") < segments.indexOf("DB"), "the MPF index comes before the first quantization table")
    }

    @Test
    fun thePrimarysJfifEndsInAmpfAndKeepsItsValues() {
        val joined = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        assertContentEquals(JFIF.copyOfRange(4, JFIF.size) + "AMPF".encodeToByteArray(), joined.app0Payload())

        val noJfif = bytes(0xFF, 0xD8, 0xFF, 0xDB, 0, 4, 1, 2) + scan(1)
        val fromNoJfif = UltraHdr.join(noJfif, jpeg(2), metadata)
        assertContentEquals("JFIF".encodeToByteArray() + bytes(0, 1, 1, 0, 0, 1, 0, 1, 0, 0) + "AMPF".encodeToByteArray(), fromNoJfif.app0Payload())
        assertNotNull(UltraHdr.gainmapOf(fromNoJfif))

        val thumbnail = bytes(0xFF, 0xE0, 0, 22, 0x4A, 0x46, 0x49, 0x46, 0, 1, 2, 1, 0, 72, 0, 72, 1, 1, 9, 9, 9, 0x41, 0x4D, 0x50, 0x46)
        val exifFirst = bytes(0xFF, 0xD8, 0xFF, 0xE1, 0, 4, 0x45, 0x78) + thumbnail + jpeg(1).copyOfRange(2 + JFIF.size, jpeg(1).size)
        val fromExifFirst = UltraHdr.join(exifFirst, jpeg(2), metadata)
        assertContentEquals(JFIF.copyOfRange(4, JFIF.size) + "AMPF".encodeToByteArray(), fromExifFirst.app0Payload(), "its fields, no thumbnail")
        val app0s = mutableListOf<Int>()
        walkJpegSegments(fromExifFirst) { marker, _, _ -> if (marker == MARKER_APP0) app0s += marker; true }
        assertEquals(1, app0s.size, "one JFIF in the primary")

        val gainmap = assertNotNull(UltraHdr.gainmapOf(joined)).jpeg
        assertContentEquals(JFIF.copyOfRange(4, JFIF.size), gainmap.app0Payload(), "the gain map's JFIF as it was")
    }

    @Test
    fun aPrimarysOtherApp0StaysBehindItsJfif() {
        val avi1 = bytes(0xFF, 0xE0, 0, 6, 0x41, 0x56, 0x49, 0x31)
        val primary = bytes(0xFF, 0xD8) + avi1 + bytes(0xFF, 0xDB, 0, 4, 1, 2) + scan(1)
        val joined = UltraHdr.join(primary, jpeg(2), metadata)
        val primaryBytes = joined.copyOfRange(0, UltraHdr.gainmapRange(joined)!!.first.toInt())
        assertTrue(primaryBytes.decodeToString().contains("AVI1"), "kept")
        assertEquals("JFIF", primaryBytes.app0Payload().decodeToString(0, 4), "the JFIF comes first")
    }

    @Test
    fun theXmpAloneIsEnoughWithoutTheIsoBlock() {
        val xmp = """<x:xmpmeta><rdf:Description xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0"
            hdrgm:GainMapMax="2.3" hdrgm:HDRCapacityMax="2.3"/></x:xmpmeta>"""
        assertClose(metadata, assertNotNull(HdrgmXmp.decode(xmp)), "the format's defaults fill the rest")
    }

    @Test
    fun xmpElementsAndPerChannelSequencesAreRead() {
        val xmp = """<rdf:Description xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/">
            <hdrgm:GainMapMax><rdf:Seq><rdf:li>1.5</rdf:li><rdf:li>2</rdf:li><rdf:li>2.5</rdf:li></rdf:Seq></hdrgm:GainMapMax>
            <hdrgm:HDRCapacityMax>2.5</hdrgm:HDRCapacityMax></rdf:Description>"""
        val read = assertNotNull(HdrgmXmp.decode(xmp))
        assertEquals(listOf(1.5, 2.0, 2.5), read.gainMapMax)
        assertEquals(2.5, read.hdrCapacityMax)
    }

    @Test
    fun anHdrBaseImageIsNotRead() {
        val xmp = """<rdf:Description xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:GainMapMax="2"
            hdrgm:HDRCapacityMax="2" hdrgm:BaseRenditionIsHDR="True"/>"""
        assertNull(HdrgmXmp.decode(xmp))
    }

    @Test
    fun theIsoBlockRoundTripsOneAndThreeChannels() {
        assertClose(metadata, assertNotNull(IsoGainmapMetadata.decode(IsoGainmapMetadata.encode(metadata))))
        assertEquals(61, IsoGainmapMetadata.encode(metadata).size, "one channel, as libultrahdr writes it")

        val rgb = metadata.copy(gainMapMax = listOf(1.0, 2.0, 3.0), gainMapMin = listOf(-0.5, 0.0, 0.0))
        val encoded = IsoGainmapMetadata.encode(rgb)
        assertEquals(141, encoded.size)
        assertClose(rgb, assertNotNull(IsoGainmapMetadata.decode(encoded)))
    }

    @Test
    fun rejoiningDropsTheOldIndexAndMetadata() {
        val once = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        val primary = once.copyOfRange(0, UltraHdr.gainmapRange(once)!!.first.toInt())
        val gainmap = assertNotNull(UltraHdr.gainmapOf(once)).jpeg
        val twice = UltraHdr.join(primary, gainmap, metadata)
        assertContentEquals(once, twice)
    }

    @Test
    fun addingExifKeepsTheGainmapFindable() {
        val joined = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0)
        val withExif = ImageMetadataScrubber.withExif(joined, tiff)
        assertClose(metadata, assertNotNull(UltraHdr.gainmapOf(withExif)).metadata)
    }

    @Test
    fun scrubbingKeepsTheGainmapFindable() {
        val joined = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        val scrubbed = ImageMetadataScrubber.scrub(joined)
        assertClose(metadata, assertNotNull(UltraHdr.gainmapOf(scrubbed)).metadata)
    }

    @Test
    fun aHeaderCutOffBeforeTheScanMayStillHaveAnMpfIndex() {
        val joined = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        assertTrue(UltraHdr.mayHaveMpfBeyond(joined.copyOf(40)), "cut inside the XMP")
        assertFalse(UltraHdr.mayHaveMpfBeyond(jpeg(1, 2)), "the whole header was there, scan reached")
    }

    @Test
    fun anMpfImageThePrimaryDoesntDeclareIsNotAGainmap() {
        // A camera's large preview: an MPF second image, with no hdrgm XMP or ISO block in the primary.
        val joined = UltraHdr.join(jpeg(1), jpeg(2), metadata)
        val primaryEnd = UltraHdr.gainmapRange(joined)!!.first.toInt()
        val undeclared = joined.copyOf()
        for (word in listOf("hdr-gain-map", "21496")) {
            var at = joined.decodeToString(0, primaryEnd).indexOf(word)
            while (at >= 0) {
                word.indices.forEach { undeclared[at + it] = 'x'.code.toByte() }
                at = joined.decodeToString(0, primaryEnd).indexOf(word, at + 1)
            }
        }
        assertNull(UltraHdr.gainmapRange(undeclared))
    }

    @Test
    fun aPlainJpegHasNoGainmap() {
        assertNull(UltraHdr.gainmapOf(jpeg(1, 2)))
    }

    private fun scan(vararg data: Int) = bytes(0xFF, 0xDA, 0, 4, 0, 0) + bytes(*data) + bytes(0xFF, 0xD9)

    // JFIF 1.02, dots per inch, 72 x 72.
    private val JFIF = bytes(0xFF, 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 2, 1, 0, 72, 0, 72, 0, 0)

    private fun jpeg(vararg data: Int) = bytes(0xFF, 0xD8) + JFIF + bytes(0xFF, 0xDB, 0, 4, 1, 2) + scan(*data)

    private fun ByteArray.app0Payload(): ByteArray {
        var first: Pair<Int, ByteArray>? = null
        walkJpegSegments(this) { marker, payload, end -> first = marker to copyOfRange(payload, end); false }
        assertEquals(MARKER_APP0, first?.first, "APP0 right after SOI")
        return first!!.second
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun assertClose(expected: GainmapMetadata, actual: GainmapMetadata, message: String = "") {
        // One value stands for all three channels.
        fun close(a: List<Double>, b: List<Double>) = (0 until maxOf(a.size, b.size)).all { abs(a[it % a.size] - b[it % b.size]) < 1e-5 }
        assertTrue(
            close(expected.gainMapMin, actual.gainMapMin) && close(expected.gainMapMax, actual.gainMapMax) &&
                close(expected.gamma, actual.gamma) && close(expected.offsetSdr, actual.offsetSdr) &&
                close(expected.offsetHdr, actual.offsetHdr) && abs(expected.hdrCapacityMin - actual.hdrCapacityMin) < 1e-5 &&
                abs(expected.hdrCapacityMax - actual.hdrCapacityMax) < 1e-5,
            "$message: expected $expected, got $actual",
        )
    }
}

/** The segments ahead of the scan, by marker ("E0", "DB") or "MPF" for the MPF index. */
internal fun ByteArray.segmentNames(): List<String> = mutableListOf<String>().also { names ->
    walkJpegSegments(this) { marker, payload, end ->
        names += if (startsWith(this, payload, end, MPF_HEADER)) "MPF" else marker.toString(16).uppercase()
        true
    }
}

/** Where the first APP1's payload starts. */
internal fun ByteArray.indexOfExif(): Int {
    var at = -1
    walkJpegSegments(this) { marker, payload, _ -> if (marker == MARKER_APP1) at = payload; at < 0 }
    return at
}
