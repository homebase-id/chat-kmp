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
    private val read = mutableListOf<HlsSegments.Segment>()
    private val first = HlsSegments.Segment(0, 48)
    private val second = HlsSegments.Segment(48, 32)

    private fun plain(segment: HlsSegments.Segment) = ByteArray((segment.length - 4).toInt()) { (segment.offset + it).toByte() }

    private suspend fun read(start: Long, length: Long?) = segments.read(start, length) { read += it; plain(it) }

    @Test
    fun eachByteRangeIsASegmentAndOneWithoutAnOffsetFollowsTheOneBefore() {
        assertEquals(listOf(first, second, HlsSegments.Segment(80, 32)), segments.all)
    }

    @Test
    fun aWholeSegmentIsThatSegmentDecrypted() = runTest {
        assertContentEquals(plain(second), read(48, 32))
        assertEquals(listOf(second), read)
    }

    @Test
    fun aReadResumedInsideASegmentDecryptsItWholeAndStartsWhereItLeftOff() = runTest {
        assertContentEquals(plain(second).copyOfRange(10, 28), read(58, 22))
        assertEquals(listOf(second), read)
    }

    @Test
    fun aReadRunningPastItsSegmentGetsThatSegmentsEndOnly() = runTest {
        assertContentEquals(plain(first).copyOfRange(4, 44), read(4, null))
        assertContentEquals(plain(first), read(0, 112))
        assertEquals(listOf(first, first), read)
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
