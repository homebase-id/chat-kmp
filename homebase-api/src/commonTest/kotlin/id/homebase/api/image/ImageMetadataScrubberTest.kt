package id.homebase.api.image

import id.homebase.api.lib.image.ImageFormatDetector
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Pins the metadata scrub (#1297). Builds JPEG/PNG byte streams by hand rather than shipping
 * binary fixtures, so the exact segments under test are visible here.
 */
class ImageMetadataScrubberTest {

    // --- builders -------------------------------------------------------------

    private fun seg(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) +
            payload
    }

    /** An EXIF APP1 payload with Orientation and a GPS IFD pointer, little-endian. */
    private fun exifPayload(orientation: Int): ByteArray {
        val header = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00)
        val tiff = mutableListOf<Byte>()
        tiff += listOf(0x49, 0x49, 0x2A, 0x00).map { it.toByte() }        // II, 42
        tiff += listOf(0x08, 0x00, 0x00, 0x00).map { it.toByte() }        // IFD0 @ 8
        tiff += listOf(0x02, 0x00).map { it.toByte() }                    // 2 entries
        // Orientation
        tiff += listOf(0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00).map { it.toByte() }
        tiff += listOf(orientation, 0x00, 0x00, 0x00).map { it.toByte() }
        // GPSInfo IFD pointer (tag 0x8825) — the thing that must not survive
        tiff += listOf(0x25, 0x88, 0x04, 0x00, 0x01, 0x00, 0x00, 0x00).map { it.toByte() }
        tiff += listOf(0x26, 0x00, 0x00, 0x00).map { it.toByte() }
        tiff += listOf(0x00, 0x00, 0x00, 0x00).map { it.toByte() }        // no next IFD
        // GPS IFD at 0x26: one entry, GPSLatitude-ish marker bytes
        tiff += listOf(0x01, 0x00).map { it.toByte() }
        tiff += listOf(0x02, 0x00, 0x05, 0x00, 0x01, 0x00, 0x00, 0x00).map { it.toByte() }
        tiff += listOf(0x37, 0x37, 0x34, 0x39).map { it.toByte() }        // "7749"
        tiff += listOf(0x00, 0x00, 0x00, 0x00).map { it.toByte() }
        return header + tiff.toByteArray()
    }

    private val scanData = ByteArray(64) { (it % 251).toByte() }

    private fun jpeg(
        withExif: Boolean = true,
        orientation: Int = 6,
        withJfif: Boolean = true,
        withIcc: Boolean = true,
        withComment: Boolean = true,
        xmp: String? = null,
    ): ByteArray {
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) // SOI
        if (withJfif) out += seg(0xE0, "JFIF".encodeToByteArray() + byteArrayOf(1, 1, 0, 0, 1, 0, 1, 0, 0))
        if (xmp != null) out += xmpSeg(xmp)
        if (withExif) out += seg(0xE1, exifPayload(orientation))
        if (withComment) out += seg(0xFE, "Shot on SecretCamera by Jane".encodeToByteArray())
        if (withIcc) out += seg(0xE2, "ICC_PROFILE".encodeToByteArray() + ByteArray(8) { 9 })
        out += seg(0xDB, ByteArray(65) { 3 })              // DQT — must survive
        out += seg(0xC0, byteArrayOf(8, 0, 16, 0, 16, 1, 0x11, 0)) // SOF0
        out += byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0x3F, 0) // SOS
        out += scanData
        out += byteArrayOf(0xFF.toByte(), 0xD9.toByte())   // EOI
        return out
    }

    private fun xmpSeg(xmp: String) = seg(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray() + xmp.encodeToByteArray())

    private fun ByteArray.indexOfSub(needle: ByteArray, from: Int = 0): Int =
        (from..size - needle.size).firstOrNull { at -> needle.indices.all { this[at + it] == needle[it] } } ?: -1

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val len = data.size
        return byteArrayOf(
            ((len shr 24) and 0xFF).toByte(), ((len shr 16) and 0xFF).toByte(),
            ((len shr 8) and 0xFF).toByte(), (len and 0xFF).toByte(),
        ) + type.encodeToByteArray() + data + byteArrayOf(0, 0, 0, 0) // crc placeholder
    }

    private fun png(withExif: Boolean = true): ByteArray {
        var out = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
        out += pngChunk("IHDR", ByteArray(13) { 1 })
        if (withExif) out += pngChunk("eXIf", exifPayload(1))
        if (withExif) out += pngChunk("tEXt", "SoftwareSecretApp".encodeToByteArray())
        out += pngChunk("IDAT", ByteArray(32) { 7 })
        out += pngChunk("IEND", ByteArray(0))
        return out
    }

    private fun ByteArray.containsSub(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    // --- JPEG -----------------------------------------------------------------

    @Test
    fun jpeg_dropsExifAndComment_keepsPixelData() {
        val src = jpeg()
        val out = ImageMetadataScrubber.scrub(src)

        assertFalse(out.containsSub("7749".encodeToByteArray()), "GPS bytes must not survive")
        assertFalse(
            out.containsSub("Shot on SecretCamera by Jane".encodeToByteArray()),
            "comment must not survive",
        )
        assertTrue(out.containsSub(scanData), "compressed pixel data must be bit-identical")
        assertTrue(out.size < src.size, "scrubbed output should be smaller")
    }

    // An Ultra HDR JPEG's primary XMP, as a camera writes it: the gain-map declaration plus things that identify.
    private val ultraHdrXmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
          xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" xmlns:exif="http://ns.adobe.com/exif/1.0/" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
          hdrgm:Version="1.0" exif:GPSLatitude="51,30.1N" GCamera:Owner="Jane Secret">
          <Container:Directory><rdf:Seq>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="2047" Item:URI="evil"/></rdf:li>
          </rdf:Seq></Container:Directory>
        </rdf:Description></rdf:RDF></x:xmpmeta>"""

    @Test
    fun jpeg_keepsAGainmapDeclarationAndNothingElseOfItsXmp() {
        val out = ImageMetadataScrubber.scrub(jpeg(xmp = ultraHdrXmp)).decodeToString()

        assertTrue("hdrgm:Version=\"1.0\"" in out, out)
        assertTrue("Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\"" in out, out)
        assertTrue("Item:Semantic=\"GainMap\" Item:Mime=\"image/jpeg\" Item:Length=\"2047\"" in out, out)
        for (gone in listOf("51,30.1N", "Jane Secret", "evil")) assertFalse(gone in out, "$gone survived")
    }

    @Test
    fun jpeg_keepsNoDirectoryWhenItHoldsAnythingButThePrimaryAndGainmap() {
        val motionPhoto = ultraHdrXmp.replace(
            "</rdf:Seq>",
            "<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Semantic=\"MotionPhoto\" Item:Mime=\"video/mp4\" Item:Length=\"900\"/></rdf:li></rdf:Seq>",
        )
        val hidden = ultraHdrXmp.replace("<rdf:Seq>", "<rdf:Seq><!-- <Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\" Item:Length=\"1\"/> -->")
        val elementForm = ultraHdrXmp.replace(
            "<Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\"/>",
            "<Container:Item><Item:Semantic>Primary</Item:Semantic></Container:Item>",
        )
        val oddValue = ultraHdrXmp.replace("Item:Length=\"2047\"", "Item:Length=\"SN4XK29\"")
        for (xmp in listOf(motionPhoto, hidden, elementForm, oddValue)) {
            val out = ImageMetadataScrubber.scrub(jpeg(xmp = xmp)).decodeToString()
            assertTrue("hdrgm:Version=\"1.0\"" in out, out)
            assertFalse("Container:Directory" in out, out)
            for (gone in listOf("video/mp4", "SN4XK29", "51,30.1N")) assertFalse(gone in out, "$gone survived")
        }
    }

    @Test
    fun jpeg_readsASingleQuotedVersion() {
        val out = ImageMetadataScrubber.scrub(jpeg(xmp = ultraHdrXmp.replace("hdrgm:Version=\"1.0\"", "hdrgm:Version='1.0'"))).decodeToString()
        assertTrue("hdrgm:Version=\"1.0\"" in out, out)
    }

    @Test
    fun jpeg_dropsAGainmapXmpWhoseRebuildWouldNotFitASegment() {
        val many = (1..1000).joinToString("") { "<Container:Item Item:Semantic='Primary' Item:Mime='image/jpeg'/>" }
        val xmp = "<x:xmpmeta hdrgm:Version=\"1.0\" xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\"><Container:Directory>$many</Container:Directory></x:xmpmeta>"
        val out = ImageMetadataScrubber.scrub(jpeg(xmp = xmp))
        assertFalse("xmpmeta" in out.decodeToString())
        assertTrue(out.containsSub(scanData))
    }

    @Test
    fun jpeg_scrubbingAGainmapJpegTwiceChangesNothing() {
        val once = ImageMetadataScrubber.scrub(jpeg(withExif = false, xmp = ultraHdrXmp))
        assertSame(once, ImageMetadataScrubber.scrub(once))
    }

    @Test
    fun jpeg_reEmitsOrientationBeforeTheGainmapXmp() {
        val out = ImageMetadataScrubber.scrub(jpeg(orientation = 6, xmp = ultraHdrXmp))
        val exif = out.indexOfSub("Exif".encodeToByteArray() + byteArrayOf(0, 0))
        assertTrue(exif in 0 until out.indexOfSub("xmpmeta".encodeToByteArray()), "orientation EXIF before the XMP")
    }

    // A writer that puts the MPF index before the XMP: the XMP shrinks, so the index's offsets must move with it.
    @Test
    fun jpeg_movesTheMpfIndexWithWhatItPointsAt() {
        val secondary = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(40) { 7 } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        fun build(primarySize: Int, offset: Int): ByteArray {
            val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8, 0, 1, 0xB0.toByte(), 0x02, 0, 7, 0, 0, 0, 32, 0, 0, 0, 26, 0, 0, 0, 0)
            fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
            val entries = u32(0x00030000) + u32(primarySize) + u32(0) + ByteArray(4) + u32(0) + u32(secondary.size) + u32(offset) + ByteArray(4)
            var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
            out += seg(0xE2, "MPF".encodeToByteArray() + byteArrayOf(0) + tiff + entries)
            out += xmpSeg(ultraHdrXmp)
            out += seg(0xDB, ByteArray(65) { 3 }) + seg(0xC0, byteArrayOf(8, 0, 16, 0, 16, 1, 0x11, 0))
            out += byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0x3F, 0) + scanData + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            return out
        }
        val tiffAt = 2 + 4 + 4
        val primary = build(0, 0).size
        val src = build(primary, primary - tiffAt) + secondary

        val out = ImageMetadataScrubber.scrub(src)
        fun u32(at: Int) = ((out[at].toInt() and 0xFF) shl 24) or ((out[at + 1].toInt() and 0xFF) shl 16) or ((out[at + 2].toInt() and 0xFF) shl 8) or (out[at + 3].toInt() and 0xFF)
        val entries = tiffAt + 26
        val newPrimary = out.size - secondary.size
        assertTrue(newPrimary < primary, "the XMP shrank")
        assertEquals(newPrimary, u32(entries + 4), "the primary image's size")
        assertEquals(newPrimary, tiffAt + u32(entries + 16 + 8), "the gain map's offset lands on its SOI")
    }

    @Test
    fun jpeg_movesTheMpfIndexWhenWhatWentAheadOfItWasDroppedBehindIt() {
        // The orientation EXIF behind the index is dropped and re-emitted ahead of it, the same size: the primary keeps
        // its size, but the gain map is nearer the index.
        val soiEoi = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val exif = ImageMetadataScrubber.withOrientation(soiEoi, 6).let { it.copyOfRange(2, it.size - 2) }
        val secondary = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(40) { 7 } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        fun build(primarySize: Int, offset: Int): ByteArray {
            val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8, 0, 1, 0xB0.toByte(), 0x02, 0, 7, 0, 0, 0, 32, 0, 0, 0, 26, 0, 0, 0, 0)
            fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
            val entries = u32(0x00030000) + u32(primarySize) + u32(0) + ByteArray(4) + u32(0) + u32(secondary.size) + u32(offset) + ByteArray(4)
            var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
            out += seg(0xE2, "MPF".encodeToByteArray() + byteArrayOf(0) + tiff + entries)
            out += exif
            out += seg(0xDB, ByteArray(65) { 3 }) + seg(0xC0, byteArrayOf(8, 0, 16, 0, 16, 1, 0x11, 0))
            out += byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0x3F, 0) + scanData + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            return out
        }
        val primary = build(0, 0).size
        val src = build(primary, primary - (2 + 4 + 4)) + secondary

        val out = ImageMetadataScrubber.scrub(src)
        assertEquals(src.size, out.size, "the EXIF moved, the same size")
        val tiffAt = out.indexOfSub("MPF".encodeToByteArray() + byteArrayOf(0)) + 4
        fun u32(at: Int) = ((out[at].toInt() and 0xFF) shl 24) or ((out[at + 1].toInt() and 0xFF) shl 16) or ((out[at + 2].toInt() and 0xFF) shl 8) or (out[at + 3].toInt() and 0xFF)
        assertEquals(primary, tiffAt + u32(tiffAt + 26 + 16 + 8), "the gain map's offset lands on its SOI")
    }

    private fun ByteArray.mpfBeforeTables() = segmentNames().let { it.indexOf("MPF") < it.indexOf("DB") }

    @Test
    fun jpeg_anAndroidUltraHdrComesOutLaidOutAsTheWriterLaysItOut() {
        val android = ImageMetadataScrubber.withOrientation(LibraryPhoto.ANDROID_ULTRA_HDR.bytes, 6)
        assertFalse(android.mpfBeforeTables(), "the fixture is laid out as Android writes it")

        val out = ImageMetadataScrubber.scrub(android)

        assertEquals(listOf("E0", "E1", "E1", "E2", "MPF"), out.segmentNames().take(5), "JFIF, EXIF, XMP, the ISO version, then the MPF index")
        assertTrue(startsWith(out, out.indexOfExif(), out.size, "Exif".encodeToByteArray()), "the first APP1 is the EXIF")
        assertTrue(out.containsSub(byteArrayOf(0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06)), "Orientation 6 kept")
        assertTrue(out.indexOfSub("AMPF".encodeToByteArray()) in 0 until out.indexOfSub(MPF_HEADER), "the JFIF ends in AMPF")
        val before = UltraHdr.gainmapOf(android)!!
        val after = UltraHdr.gainmapOf(out)!!
        assertEquals(before.metadata, after.metadata)
        val scan = { jpeg: ByteArray -> jpeg.copyOfRange(jpeg.indexOfSub(byteArrayOf(0xFF.toByte(), MARKER_SOS.toByte())), jpeg.size) }
        assertContentEquals(scan(before.jpeg), scan(after.jpeg), "the gain map's pixels are untouched")
        assertIs<ImageMetadataScrubber.Outcome.NothingToStrip>(ImageMetadataScrubber.scrubWithOutcome(out), "scrubbing again changes nothing")
    }

    // [source] with [segment] right after its gain map's SOI, and the MPF index's gain-map size grown to match.
    private fun withGainmapSegment(source: ByteArray, segment: ByteArray): ByteArray {
        val gainmapAt = UltraHdr.gainmapRange(source)!!.first.toInt()
        val out = source.copyOfRange(0, gainmapAt + 2) + segment + source.copyOfRange(gainmapAt + 2, source.size)
        val tiff = out.indexOfSub(MPF_HEADER) + MPF_HEADER.size
        val index = mpfEntries(out, tiff, out.size)!!
        val size = index.list + 16 + 4
        val grown = readU32(out, size, index.little) + segment.size
        for (k in 0 until 4) out[size + if (index.little) k else 3 - k] = (grown ushr (8 * k)).toByte()
        return out
    }

    @Test
    fun jpeg_anUltraHdrTheWritersLayoutWouldLoseFromKeepsItsOwn() {
        val android = LibraryPhoto.ANDROID_ULTRA_HDR.bytes
        val appleXmp = jpegSegment(MARKER_APP1, XMP_JPEG_HEADER + "<x:xmpmeta xmlns:HDRGainMap=\"http://ns.apple.com/HDRGainMap/1.0/\"/>".encodeToByteArray())
        val newerIso = jpegSegment(MARKER_APP2, "urn:iso:std:iso:ts:21496:-1\u0000".encodeToByteArray() + byteArrayOf(0, 1, 0, 1, 0))
        val cases = listOf(
            "something after the gain map" to android + ByteArray(64) { 7 },
            "XMP of another kind on the gain map" to withGainmapSegment(android, appleXmp),
            "an ISO block this doesn't read" to withGainmapSegment(android, newerIso),
        )
        for ((label, source) in cases) {
            assertTrue(UltraHdr.gainmapOf(source) != null, "$label: the gain map is still found")
            val gainmapAt = UltraHdr.gainmapRange(source)!!.first.toInt()
            val out = ImageMetadataScrubber.scrub(source)
            assertFalse(out.mpfBeforeTables(), "$label: Android's layout kept")
            assertContentEquals(source.copyOfRange(gainmapAt, source.size), out.copyOfRange(out.size - (source.size - gainmapAt), out.size), "$label: the gain map onwards untouched")
        }
    }

    @Test
    fun jpeg_aGainmapValueThatIsNotANumberLeavesTheFileAsItIs() {
        val android = LibraryPhoto.ANDROID_ULTRA_HDR.bytes
        val gainmapAt = UltraHdr.gainmapRange(android)!!.first.toInt()
        // Gamma="1" and its line break's indent become Gamma="NaN" with a shorter one, the same length.
        val notANumber = android.copyOf().also {
            val at = it.indexOfSub("hdrgm:Gamma=\"1\"\n        ".encodeToByteArray(), from = gainmapAt) + "hdrgm:Gamma=\"".length
            "NaN\"\n      ".encodeToByteArray().copyInto(it, at)
        }
        assertNull(UltraHdr.gainmapOf(notANumber), "NaN is not a gain-map value")
        assertFalse(ImageMetadataScrubber.scrub(notANumber).mpfBeforeTables())
    }

    @Test
    fun jpeg_dropsAnXmpThatDeclaresNoGainmap() {
        assertFalse("xmpmeta" in ImageMetadataScrubber.scrub(jpeg(xmp = ultraHdrXmp.replace("hdr-gain-map", "nothing-here"))).decodeToString())
    }

    @Test
    fun jpeg_preservesOrientation() {
        val out = ImageMetadataScrubber.scrub(jpeg(orientation = 6))
        // A minimal EXIF must remain, carrying Orientation=6 and nothing else.
        assertTrue(out.containsSub("Exif".encodeToByteArray()), "orientation EXIF must be re-emitted")
        assertTrue(
            out.containsSub(byteArrayOf(0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06)),
            "Orientation tag must survive with value 6",
        )
        assertFalse(out.containsSub(byteArrayOf(0x25, 0x88.toByte())), "GPS IFD pointer must be gone")
    }

    @Test
    fun jpeg_defaultOrientation_emitsNoExifAtAll() {
        val out = ImageMetadataScrubber.scrub(jpeg(orientation = 1))
        assertFalse(out.containsSub("Exif".encodeToByteArray()), "orientation 1 needs no EXIF block")
    }

    @Test
    fun jpeg_keepsIccAndJfif() {
        val out = ImageMetadataScrubber.scrub(jpeg())
        assertTrue(out.containsSub("ICC_PROFILE".encodeToByteArray()), "colour profile must survive")
        assertTrue(out.containsSub("JFIF".encodeToByteArray()), "JFIF must survive")
    }

    @Test
    fun jpeg_withNothingToRemove_returnsSameInstance() {
        val clean = jpeg(withExif = false, withComment = false)
        assertSame(clean, ImageMetadataScrubber.scrub(clean), "no-op must not reallocate")
    }

    @Test
    fun jpeg_malformed_returnsInputUnchanged() {
        // Marker byte where a 0xFF is required — must refuse rather than mangle the file.
        val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(40) { 0x11 }
        assertSame(broken, ImageMetadataScrubber.scrub(broken))
    }

    @Test
    fun jpeg_truncated_doesNotThrow() {
        val src = jpeg()
        for (cut in listOf(2, 5, 12, 30, 60, src.size - 3)) {
            val truncated = src.copyOfRange(0, cut)
            ImageMetadataScrubber.scrub(truncated) // must not throw
        }
    }

    @Test
    fun jpeg_exifIfdOffsetNearIntMax_doesNotThrow() {
        val base = jpeg(withExif = false)
        val tiffAt = 2 + 4 + 6
        for (ifd in listOf(Int.MAX_VALUE, Int.MAX_VALUE - 1, Int.MAX_VALUE - 5, Int.MAX_VALUE - 13)) {
            val off = ifd - tiffAt
            val bad = exifPayload(6)
            for (k in 0..3) bad[6 + 4 + k] = (off ushr (8 * k)).toByte()
            val src = base.copyOfRange(0, 2) + seg(0xE1, bad) + base.copyOfRange(2, base.size)
            ImageMetadataScrubber.scrub(src) // must not throw
        }
    }

    @Test
    fun appleHeadroom_craftedOffsetsNearIntMax_returnNullInsteadOfThrowing() {
        fun u32(v: Int) = ByteArray(4) { (v ushr (8 * it)).toByte() }
        val huge = listOf(Int.MAX_VALUE, Int.MAX_VALUE - 1, Int.MAX_VALUE - 2, Int.MAX_VALUE - 13)
        for (h in huge) {
            // IFD0 at h
            val a = byteArrayOf(0x49, 0x49, 0x2A, 0x00) + u32(h) + ByteArray(32)
            assertNull(ImageMetadataScrubber.appleHeadroomTags(a))
            // IFD0 holds ExifIFD pointer to h
            val entry = byteArrayOf(0x69, 0x87.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00) + u32(h)
            val b = byteArrayOf(0x49, 0x49, 0x2A, 0x00) + u32(8) + byteArrayOf(1, 0) + entry + ByteArray(8)
            assertNull(ImageMetadataScrubber.appleHeadroomTags(b))
            // ExifIFD at 8+14 holds a MakerNote pointer to h
            val mn = byteArrayOf(0x7C, 0x92.toByte(), 0x07, 0x00, 0x01, 0x00, 0x00, 0x00) + u32(h)
            val ifd0 = byteArrayOf(0x49, 0x49, 0x2A, 0x00) + u32(8) + byteArrayOf(1, 0) +
                byteArrayOf(0x69, 0x87.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00) + u32(26) + ByteArray(4)
            val c = ifd0 + byteArrayOf(1, 0) + mn + ByteArray(8)
            assertNull(ImageMetadataScrubber.appleHeadroomTags(c))
            // MakerNote at 44 whose tag 33 SRATIONAL points at h - 3, so the old at + 8 wrapped
            val mnAt44 = byteArrayOf(0x7C, 0x92.toByte(), 0x07, 0x00, 0x01, 0x00, 0x00, 0x00) + u32(44)
            val tag33 = byteArrayOf(0x21, 0x00, 0x0A, 0x00, 0x01, 0x00, 0x00, 0x00) + u32(h - 3 - 44)
            val d = ifd0 + byteArrayOf(1, 0) + mnAt44 + ByteArray(4) +
                "Apple iOS\u0000".encodeToByteArray() + byteArrayOf(0, 1, 0x49, 0x49) + byteArrayOf(1, 0) + tag33 + ByteArray(8)
            assertNull(ImageMetadataScrubber.appleHeadroomTags(d))
        }
    }

    // --- PNG ------------------------------------------------------------------

    @Test
    fun png_dropsExifAndTextChunks_keepsImageData() {
        val src = png()
        val out = ImageMetadataScrubber.scrub(src)
        assertFalse(out.containsSub("eXIf".encodeToByteArray()), "eXIf chunk must be gone")
        assertFalse(out.containsSub("SecretApp".encodeToByteArray()), "tEXt chunk must be gone")
        assertTrue(out.containsSub("IDAT".encodeToByteArray()), "image data must survive")
        assertTrue(out.containsSub("IEND".encodeToByteArray()), "IEND must survive")
    }

    @Test
    fun png_withNothingToRemove_returnsSameInstance() {
        val clean = png(withExif = false)
        assertSame(clean, ImageMetadataScrubber.scrub(clean))
    }

    // --- WebP -----------------------------------------------------------------

    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun webpChunk(type: String, data: ByteArray): ByteArray =
        type.encodeToByteArray() + le32(data.size) + data +
            if (data.size and 1 == 1) byteArrayOf(0) else ByteArray(0)

    private val vp8Data = ByteArray(40) { (it % 199).toByte() }

    /** WebP stores the raw TIFF block, without the JPEG-style Exif identifier prefix. */
    private fun exifTiff(orientation: Int) = exifPayload(orientation).copyOfRange(6, exifPayload(orientation).size)

    private fun webp(
        extended: Boolean = true,
        withExif: Boolean = true,
        orientation: Int = 6,
        withXmp: Boolean = true,
    ): ByteArray {
        var body = ByteArray(0)
        if (extended) {
            val flags = (if (withExif) 0x08 else 0) or (if (withXmp) 0x04 else 0)
            body += webpChunk("VP8X", byteArrayOf(flags.toByte(), 0, 0, 0, 0x0F, 0, 0, 0x0F, 0))
        }
        body += webpChunk("VP8 ", vp8Data)
        if (withExif) body += webpChunk("EXIF", exifTiff(orientation))
        if (withXmp) body += webpChunk("XMP ", "<x:xmpmeta>secret-author</x:xmpmeta>".encodeToByteArray())
        return "RIFF".encodeToByteArray() + le32(4 + body.size) + "WEBP".encodeToByteArray() + body
    }

    private fun riffSizeField(b: ByteArray): Int =
        (b[4].toInt() and 0xFF) or ((b[5].toInt() and 0xFF) shl 8) or
            ((b[6].toInt() and 0xFF) shl 16) or ((b[7].toInt() and 0xFF) shl 24)

    private fun vp8xFlags(b: ByteArray): Int {
        var i = 12
        while (i + 8 <= b.size) {
            val type = buildString { for (k in 0 until 4) append((b[i + k].toInt() and 0xFF).toChar()) }
            val size = (b[i + 4].toInt() and 0xFF) or ((b[i + 5].toInt() and 0xFF) shl 8) or
                ((b[i + 6].toInt() and 0xFF) shl 16) or ((b[i + 7].toInt() and 0xFF) shl 24)
            if (type == "VP8X") return b[i + 8].toInt() and 0xFF
            i += 8 + size + (size and 1)
        }
        return -1
    }

    @Test
    fun webp_dropsExifAndXmp_keepsImageData() {
        val out = ImageMetadataScrubber.scrub(webp(orientation = 1))
        assertFalse(out.containsSub("7749".encodeToByteArray()), "GPS bytes must not survive")
        assertFalse(out.containsSub("secret-author".encodeToByteArray()), "XMP must not survive")
        assertTrue(out.containsSub(vp8Data), "image data must be untouched")
    }

    @Test
    fun webp_clearsVp8xFlagsForRemovedChunks() {
        val out = ImageMetadataScrubber.scrub(webp(orientation = 1))
        val flags = vp8xFlags(out)
        assertTrue(flags >= 0, "VP8X must still be present")
        assertEquals(0, flags and 0x08, "EXIF flag must be cleared")
        assertEquals(0, flags and 0x04, "XMP flag must be cleared")
    }

    @Test
    fun webp_rewritesRiffSize() {
        val out = ImageMetadataScrubber.scrub(webp(orientation = 1))
        assertEquals(
            out.size - 8, riffSizeField(out),
            "RIFF size field must match the shortened file, or decoders reject it",
        )
    }

    @Test
    fun webp_preservesOrientation() {
        val out = ImageMetadataScrubber.scrub(webp(orientation = 6))
        assertTrue(out.containsSub("EXIF".encodeToByteArray()), "orientation EXIF chunk must be re-emitted")
        assertTrue(
            out.containsSub(byteArrayOf(0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06)),
            "Orientation must survive with value 6",
        )
        assertFalse(out.containsSub("7749".encodeToByteArray()), "GPS must still be gone")
        assertEquals(0x08, vp8xFlags(out) and 0x08, "EXIF flag must stay set when EXIF is re-emitted")
        assertEquals(0, vp8xFlags(out) and 0x04, "XMP flag must still be cleared")
        assertEquals(out.size - 8, riffSizeField(out))
    }

    @Test
    fun webp_simpleFormat_withNothingToRemove_returnsSameInstance() {
        val clean = webp(extended = false, withExif = false, withXmp = false)
        assertSame(clean, ImageMetadataScrubber.scrub(clean))
    }

    @Test
    fun webp_truncated_doesNotThrow() {
        val src = webp()
        for (cut in listOf(12, 14, 20, 30, src.size - 3)) {
            ImageMetadataScrubber.scrub(src.copyOfRange(0, cut))
        }
    }

    // --- other formats --------------------------------------------------------

    @Test
    fun unknownFormat_passesThrough() {
        val gif = "GIF89a".encodeToByteArray() + ByteArray(20) { 4 }
        assertSame(gif, ImageMetadataScrubber.scrub(gif))
        val empty = ByteArray(0)
        assertContentEquals(empty, ImageMetadataScrubber.scrub(empty))
    }

    // The send path warns on both, so neither a new format nor a broken file leaks silently.
    @Test
    fun outcome_tellsUnsupportedAndUnparseableApartFromClean() {
        listOf(jpeg(), png(), webp(), LibraryPhoto.HEIC_GEOTAGGED.bytes).forEach {
            assertIs<ImageMetadataScrubber.Outcome.Scrubbed>(ImageMetadataScrubber.scrubWithOutcome(it), ImageFormatDetector.detectFormat(it))
        }
        assertEquals(ImageMetadataScrubber.Outcome.NothingToStrip, ImageMetadataScrubber.scrubWithOutcome(jpeg(withExif = false, withComment = false)))
        val avif = LibraryPhoto.HEIC_GEOTAGGED.bytes.copyOf().also { "avif".encodeToByteArray().copyInto(it, 8) }
        val bmp = "BM".encodeToByteArray() + ByteArray(30)
        val gif = "GIF89a".encodeToByteArray() + ByteArray(20) { 4 }
        listOf(gif, bmp, avif, ByteArray(0)).forEach {
            assertEquals(ImageMetadataScrubber.Outcome.UnsupportedFormat, ImageMetadataScrubber.scrubWithOutcome(it), it.decodeToString(0, minOf(12, it.size)))
        }
    }

    @Test
    fun malformedFiles_areUnparseable() {
        val hugeChunk = byteArrayOf(0x80.toByte(), 0, 0, 0)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(40) { 0x11 }
        val png = png().copyOfRange(0, 8) + hugeChunk + "tEXt".encodeToByteArray() + ByteArray(8)
        val webp = "RIFF".encodeToByteArray() + le32(20) + "WEBP".encodeToByteArray() +
            "EXIF".encodeToByteArray() + hugeChunk.reversedArray() + ByteArray(8)
        listOf(jpeg, png, webp).forEach {
            assertEquals(ImageMetadataScrubber.Outcome.Unparseable, ImageMetadataScrubber.scrubWithOutcome(it), ImageFormatDetector.detectFormat(it))
            assertSame(it, ImageMetadataScrubber.scrub(it))
        }
    }

    @Test
    fun aFileCutOffInsideItsMetadata_dropsTheRest() {
        val jpegCutInExif = jpeg().copyOfRange(0, 30)
        val jpegOut = assertIs<ImageMetadataScrubber.Outcome.Scrubbed>(ImageMetadataScrubber.scrubWithOutcome(jpegCutInExif)).bytes
        assertFalse(jpegOut.containsSub(byteArrayOf(0xFF.toByte(), 0xE1.toByte())), "truncated EXIF survived")

        val fullWebp = webp()
        val webpCutInXmp = fullWebp.copyOfRange(0, fullWebp.size - 3)
        val webpOut = assertIs<ImageMetadataScrubber.Outcome.Scrubbed>(ImageMetadataScrubber.scrubWithOutcome(webpCutInXmp)).bytes
        assertFalse(webpOut.containsSub("secret-author".encodeToByteArray()), "truncated XMP survived")
    }
}
