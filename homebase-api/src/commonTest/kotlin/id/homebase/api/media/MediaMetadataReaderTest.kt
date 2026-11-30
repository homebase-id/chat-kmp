package id.homebase.api.media

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.FileRanges
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.image.ImageMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.UtcOffset
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

class MediaMetadataReaderTest {

    private fun be32(v: Int) = ByteArray(4) { (v ushr (24 - 8 * it)).toByte() }
    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { all, b -> all + b }
        val name = ByteArray(4) { type[it].code.toByte() }
        return be32(8 + content.size) + name + content
    }

    // Android and ffmpeg: moov/udta/©xyz with a length, a language and the text.
    private fun androidMoov(text: String) = text.encodeToByteArray().let { box("moov", box("udta", box("©xyz", be16(it.size), be16(0x15C7), it))) }

    // moov/meta with hdlr, keys naming each entry, and ilst holding each under its 1-based index, as UTF-8 text.
    private fun keyedMoov(vararg entries: Pair<String, String>, type: Int = 1): ByteArray {
        fun key(name: String) = name.encodeToByteArray().let { be32(8 + it.size) + "mdta".encodeToByteArray() + it }
        val keys = box("keys", ByteArray(4), be32(entries.size), *entries.map { key(it.first) }.toTypedArray())
        fun item(index: Int, value: String) = value.encodeToByteArray().let { be32(8 + 16 + it.size) + be32(index) + box("data", be32(type), be32(0), it) }
        val ilst = box("ilst", *entries.mapIndexed { i, (_, value) -> item(i + 1, value) }.toTypedArray())
        return box("moov", box("meta", box("hdlr", ByteArray(24)), keys, ilst))
    }

    // iPhone: the location key second.
    private fun appleMoov(text: String) = keyedMoov("com.apple.quicktime.make" to "Apple", "com.apple.quicktime.location.ISO6709" to text)

    // A camera's layout: the moov after the media.
    private fun video(moov: ByteArray, mdatBytes: Int = 100_000) =
        box("ftyp", "qt  ".encodeToByteArray(), ByteArray(4)) + box("mdat", ByteArray(mdatBytes)) + moov

    private fun files(bytes: ByteArray) = OkioFileOperationsProvider(FakeFileSystem().also { it.write("/v.mp4".toPath()) { write(bytes) } }, "/cache")

    private suspend fun location(bytes: ByteArray) = MediaMetadataReader(files(bytes)).videoLocation("/v.mp4")

    @Test
    fun androidsLocationIsReadFromAMoovAfterTheMediaByItsHeadersAlone() = runTest {
        val bytes = video(androidMoov("+37.7749-122.4194/"), mdatBytes = 10_000_000)
        var read = 0L
        var reads = 0
        var opens = 0
        val okio = files(bytes)
        val counting = object : FileOperationsProvider by okio {
            override suspend fun readFileRange(path: String, offset: Long, length: Int) = error("each range read would open the file again")
            override suspend fun openRanges(path: String): FileRanges {
                opens++
                val ranges = okio.openRanges(path)
                return object : FileRanges by ranges {
                    override suspend fun read(offset: Long, length: Int) = ranges.read(offset, length).also { read += it.size; reads++ }
                }
            }
        }
        assertEquals(MediaLocation(37.7749, -122.4194), MediaMetadataReader(counting).videoLocation("/v.mp4"))
        assertEquals(1, opens, "the file is opened once")
        assertEquals(2, reads, "the start of the file, then the moov")
        assertTrue(read <= 512 * 1024, "read $read bytes of ${bytes.size}")
    }

    @Test
    fun aMoovIsFoundWhenTheFileSizeIsntKnown() = runTest {
        val okio = files(video(androidMoov("+37.7749-122.4194/")))
        // A content:// provider may report a size of 0.
        val unsized = object : FileOperationsProvider by okio {
            override fun getFileSize(path: String) = 0L
            override suspend fun openRanges(path: String): FileRanges {
                val ranges = okio.openRanges(path)
                return object : FileRanges by ranges {
                    override suspend fun size() = 0L
                }
            }
        }
        assertEquals(MediaLocation(37.7749, -122.4194), MediaMetadataReader(unsized).videoLocation("/v.mp4"))
    }

    @Test
    fun aBoxHeaderAcrossTheReadWindowsEndIsReadWhole() = runTest {
        // ftyp (16) and mdat's header (8) first, so the moov's header starts 8 bytes before the first 256 KB ends.
        val bytes = video(androidMoov("+37.7749-122.4194/"), mdatBytes = 256 * 1024 - 8 - 24)
        assertEquals(MediaLocation(37.7749, -122.4194), location(bytes))
    }

    @Test
    fun aMoovLargerThanTheReadWindowIsReadWhole() = runTest {
        val text = "+37.7749-122.4194/".encodeToByteArray()
        val moov = box("moov", box("udta", box("©xyz", be16(text.size), be16(0x15C7), text)), box("free", ByteArray(300_000)))
        assertEquals(MediaLocation(37.7749, -122.4194), location(video(moov)))
    }

    @Test
    fun aFileCutOffInsideItsMoovHasNoLocation() = runTest {
        val whole = video(androidMoov("+37.7749-122.4194/"))
        assertNull(location(whole.copyOfRange(0, whole.size - 4)))
    }

    @Test
    fun anIphonesLocationKeyIsRead() = runTest {
        assertEquals(MediaLocation(55.6761, 12.5683, 14.2), location(video(appleMoov("+55.6761+012.5683+014.200/"))))
    }

    @Test
    fun anIphonesVideoGivesItsCaptureOffsetAndCamera() = runTest {
        val moov = keyedMoov(
            "com.apple.quicktime.make" to "Apple",
            "com.apple.quicktime.model" to "iPhone 15 Pro",
            "com.apple.quicktime.camera.lens_model" to "iPhone 15 Pro back camera 6.86mm f/1.78",
            "com.apple.quicktime.creationdate" to "2024-03-15T09:30:45+0530",
            "com.apple.quicktime.location.ISO6709" to "+55.6761+012.5683/",
        )
        val metadata = assertNotNull(MediaMetadataReader(files(video(moov))).video("/v.mp4"))
        assertEquals(
            VideoCaptureMetadata(MediaLocation(55.6761, 12.5683), UtcOffset(hours = 5, minutes = 30), "Apple", "iPhone 15 Pro", "iPhone 15 Pro back camera 6.86mm f/1.78"),
            metadata,
        )
    }

    @Test
    fun aCreationDateWestOfGreenwichGivesItsOffsetAndOneInUtcNone() = runTest {
        suspend fun offset(date: String) = MediaMetadataReader(files(video(keyedMoov("com.apple.quicktime.creationdate" to date)))).video("/v.mp4")?.captureUtcOffset
        assertEquals(UtcOffset(hours = -7), offset("2024-03-15T09:30:45-0700"))
        assertEquals(UtcOffset(hours = -7), offset("2024-03-15T09:30:45-07:00"))
        assertNull(offset("2024-03-15T09:30:45Z"), "UTC says nothing of where it was filmed")
        assertNull(offset("2024-03-15"))
    }

    @Test
    fun aLocationKeyWhoseTypeTheKeyImpliesIsRead() = runTest {
        assertEquals(MediaLocation(55.6761, 12.5683), location(video(keyedMoov("com.apple.quicktime.location.ISO6709" to "+55.6761+012.5683/", type = 0))))
    }

    @Test
    fun aKeyEntryClaimingAHugeSizeLeavesTheRestOfTheMetadataReadable() = runTest {
        val keys = box("keys", ByteArray(4), be32(1), be32(0x7FFFFFF0), "mdta".encodeToByteArray())
        val text = "+37.7749-122.4194/".encodeToByteArray()
        val moov = box("moov", box("meta", box("hdlr", ByteArray(24)), keys, box("ilst")), box("udta", box("©xyz", be16(text.size), be16(0x15C7), text)))
        assertEquals(MediaLocation(37.7749, -122.4194), location(video(moov)))
    }

    @Test
    fun anAndroidVideosCameraIsReadFromItsKeys() = runTest {
        val moov = keyedMoov("com.android.version" to "14", "com.android.manufacturer" to "Google", "com.android.model" to "Pixel 5")
        val metadata = assertNotNull(MediaMetadataReader(files(video(moov))).video("/v.mp4"))
        assertEquals(VideoCaptureMetadata(cameraMake = "Google", cameraModel = "Pixel 5"), metadata)
    }

    // AVAssetWriter's MP4: 3GPP loci, the bytes it wrote for 59.9139, 10.7522.
    @Test
    fun a3gppLocationBoxIsRead() = runTest {
        val loci = box(
            "loci",
            be32(0), be16(0x55C4), byteArrayOf(0, 0),
            be32(0x000AC090), be32(0x003BE9F5), be32(0),
            "earth".encodeToByteArray(), byteArrayOf(0, 0),
        )
        val place = assertNotNull(location(video(box("moov", box("udta", loci)))))
        assertEquals(59.9139, place.latitude, 1e-4)
        assertEquals(10.7522, place.longitude, 1e-4)
    }

    @Test
    fun a3gppLocationWithAUtf16NameIsRead() = runTest {
        val name = byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0, 'H'.code.toByte(), 0, 'i'.code.toByte(), 0, 0)
        val loci = box("loci", be32(0), be16(0x55C4), name, byteArrayOf(0), be32(0x000AC090), be32(0x003BE9F5), be32(0))
        val place = assertNotNull(location(video(box("moov", box("udta", loci)))))
        assertEquals(59.9139, place.latitude, 1e-4)
        assertEquals(10.7522, place.longitude, 1e-4)
    }

    @Test
    fun aTruncated3gppLocationFallsBackToAndroidsAtom() = runTest {
        val text = "+55.6761+012.5683/".encodeToByteArray()
        val xyz = box("©xyz", be16(text.size), be16(0x15C7), text)
        val place = location(video(box("moov", box("udta", box("loci", be32(0), be16(0x55C4)), xyz))))
        assertEquals(MediaLocation(55.6761, 12.5683, null), place)
    }

    @Test
    fun aVideoWithNoLocationHasNone() = runTest {
        assertNull(location(video(box("moov", box("udta")))))
        assertNull(location(box("ftyp", ByteArray(8)) + box("mdat", ByteArray(10))))
    }

    @Test
    fun aFileThatCantBeReadHasNoMetadataRatherThanAnError() = runTest {
        // Null, or empty where the platform's reader answers with no fields (iOS's ImageIO).
        fun assertNone(metadata: ImageMetadata?) = assertTrue(metadata == null || metadata == ImageMetadata(), "no metadata, got $metadata")
        val reader = MediaMetadataReader(files(ByteArray(0)))
        assertNull(reader.videoLocation("/missing.mp4"))
        assertNone(reader.image("/missing.jpg"))
        assertNone(MediaMetadataReader(files(ByteArray(64) { it.toByte() })).image("/v.mp4"))
    }

    @Test
    fun anImagesLocationIsItsGpsWhenItHasBoth() {
        val photo = ImageMetadata(latitude = 59.9139, longitude = 10.7522, altitudeMeters = 23.0)
        assertEquals(MediaLocation(59.9139, 10.7522, 23.0), photo.location)
        assertNull(photo.copy(longitude = null).location)
    }

    @Test
    fun iso6709IsReadAsCamerasWriteIt() {
        assertEquals(MediaLocation(-33.8688, 151.2093, -5.0), MediaLocation.parse("-33.8688+151.2093-005.000/"))
        assertNull(MediaLocation.parse("+91.0000+000.0000/"), "no latitude past the pole")
        assertNull(MediaLocation.parse("nowhere"))
    }
}
