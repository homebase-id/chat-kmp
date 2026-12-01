package id.homebase.api.video.hls

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HlsSegmentsTest {

    // Stored sizes 48, 32, 32; each decrypts to 4 bytes fewer, as padding would leave it.
    private val playlist = """
        #EXTM3U
        #EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x00
        #EXTINF:6.0,
        #EXT-X-BYTERANGE:48@0
        index.ts
        #EXTINF:6.0,
        #EXT-X-BYTERANGE:32@48
        index.ts
        #EXTINF:2.0,
        #EXT-X-BYTERANGE:32
        index.ts
        #EXT-X-ENDLIST
    """.trimIndent()
    private val segments = HlsSegments(playlist)
    private val read = mutableListOf<Long>()
    private val first = 0L to 48L
    private val second = 48L to 32L

    private fun plain(segment: Pair<Long, Long>) = ByteArray((segment.second - 4).toInt()) { (segment.first + it).toByte() }

    private suspend fun read(start: Long, length: Long?) = segments.read(start, length) { read += it.offset; plain(it.offset to it.length) }

    @Test
    fun eachByteRangeIsASegmentAndOneWithoutAnOffsetFollowsTheOneBefore() {
        assertEquals(listOf(first, second, 80L to 32L), segments.all.map { it.offset to it.length })
    }

    @Test
    fun everySegmentDecryptsUnderTheKeysIv() {
        val iv = "000102030405060708090a0b0c0d0e0f"
        val named = HlsSegments(playlist.replace("IV=0x00", "IV=0x$iv"))
        named.all.forEach { assertContentEquals(iv.hexToByteArray(), it.iv) }
    }

    @Test
    fun withoutAnIvASegmentDecryptsUnderItsMediaSequenceNumber() {
        val unnamed = HlsSegments(playlist.replace(",IV=0x00", "").replace("#EXTM3U", "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7"))
        assertEquals(listOf(7, 8, 9), unnamed.all.map { it.iv.last().toInt() })
        unnamed.all.forEach { segment -> assertEquals(15, segment.iv.count { it == 0.toByte() }) }
    }

    @Test
    fun aShortIvIsTheNumberItSpells() {
        val short = HlsSegments(playlist.replace("IV=0x00", "IV=0x0102"))
        short.all.forEach { assertContentEquals(ByteArray(14) + byteArrayOf(1, 2), it.iv) }
    }

    @Test
    fun aKeyLineAppliesToTheSegmentsAfterIt() {
        val rotated = HlsSegments(playlist.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x05\n#EXT-X-BYTERANGE:32@48"))
        assertEquals(listOf(0, 5, 5), rotated.all.map { it.iv.last().toInt() })
    }

    @Test
    fun aMalformedByteRangeIsSkippedButStillCountsInTheSequence() {
        val noIv = playlist.replace(",IV=0x00", "")
        for (bad in listOf("x@48", "32@x", "0@48", "-5@48")) {
            val skipped = HlsSegments(noIv.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:$bad"))
            assertEquals(listOf(first, 48L to 32L), skipped.all.map { it.offset to it.length }, bad)
            assertEquals(listOf(0, 2), skipped.all.map { it.iv.last().toInt() }, bad)
        }
    }

    @Test
    fun aWholeSegmentIsThatSegmentDecrypted() = runTest {
        assertContentEquals(plain(second), read(48, 32))
        assertEquals(listOf(second.first), read)
    }

    @Test
    fun aReadResumedInsideASegmentDecryptsItWholeAndStartsWhereItLeftOff() = runTest {
        assertContentEquals(plain(second).copyOfRange(10, 28), read(58, 22))
        assertEquals(listOf(second.first), read)
    }

    @Test
    fun aReadRunningPastItsSegmentGetsThatSegmentsEndOnly() = runTest {
        assertContentEquals(plain(first).copyOfRange(4, 44), read(4, null))
        assertContentEquals(plain(first), read(0, 112))
        assertEquals(listOf(0L, 0L), read)
    }

    @Test
    fun aReadInASegmentsPaddingHasNothing() = runTest {
        assertContentEquals(ByteArray(0), read(45, 3))
    }

    @Test
    fun pastTheLastSegmentThereIsNothing() = runTest {
        assertContentEquals(ByteArray(0), read(112, 16))
    }

    @Test
    fun aSegmentThatIsNotThereMakesTheReadNotThere() = runTest {
        assertNull(segments.read(0, 48) { null })
    }

    @Test
    fun aPlaylistWithoutByteRangesHasNoSegmentToRead() = runTest {
        assertNull(HlsSegments("#EXTM3U\nindex.ts\n").read(0, 48) { error("no segment to read") })
    }
}
