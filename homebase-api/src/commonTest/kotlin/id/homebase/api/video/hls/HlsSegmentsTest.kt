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
    private val read = mutableListOf<LongRange>()

    private fun plain(range: LongRange) = ByteArray((range.last - range.first + 1 - 4).toInt()) { (range.first + it).toByte() }

    private suspend fun read(start: Long, length: Long?) = segments.read(start, length) { read += it; plain(it) }

    @Test
    fun eachByteRangeIsASegmentAndOneWithoutAnOffsetFollowsTheOneBefore() {
        assertEquals(listOf(0L..47L, 48L..79L, 80L..111L), segments.ranges)
    }

    @Test
    fun aWholeSegmentIsThatSegmentDecrypted() = runTest {
        assertContentEquals(plain(48L..79L), read(48, 32))
        assertEquals(listOf(48L..79L), read)
    }

    @Test
    fun aReadResumedInsideASegmentDecryptsItWholeAndStartsWhereItLeftOff() = runTest {
        assertContentEquals(plain(48L..79L).copyOfRange(10, 28), read(58, 22))
        assertEquals(listOf(48L..79L), read)
    }

    @Test
    fun aReadRunningPastItsSegmentGetsThatSegmentsEndOnly() = runTest {
        assertContentEquals(plain(0L..47L).copyOfRange(4, 44), read(4, null))
        assertContentEquals(plain(0L..47L), read(0, 112))
        assertEquals(listOf(0L..47L, 0L..47L), read)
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
}
