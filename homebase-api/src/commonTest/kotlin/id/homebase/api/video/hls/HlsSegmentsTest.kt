package id.homebase.api.video.hls

import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    private val key = SecureByteArray(ByteArray(16) { (it * 7).toByte() })

    private val plain = listOf(40, 20, 31).mapIndexed { n, size -> ByteArray(size) { (n * 64 + it).toByte() } }

    // Each one encrypted alone under the playlist's IV (zero), as the segmenter stores them: 48, 32 and 32 bytes.
    private suspend fun encrypted() = plain.map { AesCbc.encrypt(it, key, ByteArray(16)) }

    private fun chunked(bytes: ByteArray, size: Int) = bytes.asList().chunked(size) { it.toByteArray() }.asFlow()

    private suspend fun Flow<ByteArray>.joined() = toList().flatMap { it.toList() }

    private val joinedPlain = plain.flatMap { it.toList() }

    @Test
    fun aStreamedPayloadDecryptsSegmentBySegmentHoweverItsChunksFall() = runTest {
        val stored = encrypted().reduce(ByteArray::plus)
        for (chunk in listOf(1, 7, 16, 50, stored.size)) {
            assertEquals(joinedPlain, segments.decrypt(chunked(stored, chunk), key).joined(), "chunks of $chunk")
        }
    }

    @Test
    fun aPayloadThatRunsPastItsLastSegmentIsAMismatch() = runTest {
        val stored = encrypted().reduce(ByteArray::plus) + ByteArray(16)
        assertFailsWith<HlsSegments.Mismatch> { segments.decrypt(chunked(stored, 10), key).toList() }
    }

    @Test
    fun aPayloadThatEndsInsideASegmentFails() = runTest {
        val stored = encrypted().reduce(ByteArray::plus)
        val failure = assertFailsWith<HlsSegments.Mismatch> { segments.decrypt(chunked(stored.copyOf(stored.size - 8), 16), key).toList() }
        assertEquals("the payload ended inside segment 3 of 3", failure.message)
    }

    @Test
    fun aRangeThatDoesNotEndOnItsSegmentsPadIsAMismatch() = runTest {
        val stored = encrypted().reduce(ByteArray::plus)
        val shifted = HlsSegments(playlist.replace("#EXT-X-BYTERANGE:48@0", "#EXT-X-BYTERANGE:64@0").replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:16@64"))
        assertTrue(shifted.streamable)
        assertFailsWith<HlsSegments.Mismatch> { shifted.decrypt(chunked(stored, 16), key).toList() }
    }

    @Test
    fun onlyOrderedRangesOfWholeBlocksCanBeStreamed() = runTest {
        assertTrue(segments.streamable)
        assertFalse(HlsSegments("#EXTM3U\nindex.ts\n").streamable)
        assertFalse(HlsSegments(playlist.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:30@48")).streamable)
        // A gap, as a skipped malformed line leaves, would drop what it covers; so would a first range past 0.
        assertFalse(HlsSegments(playlist.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:32@64")).streamable)
        assertFalse(HlsSegments(playlist.replace("#EXT-X-BYTERANGE:48@0", "#EXT-X-BYTERANGE:48@16")).streamable)
        val overlapping = HlsSegments(playlist.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:32@40"))
        assertFalse(overlapping.streamable)
        assertFailsWith<IllegalStateException> { overlapping.decrypt(flowOf(ByteArray(112)), key).toList() }
    }

    @Test
    fun thePlaylistOfDecryptedPiecesNamesEachSegmentAndPromisesNoKeyOrLength() {
        val expected = """
            #EXTM3U
            #EXTINF:6.0,
            seg0.ts
            #EXTINF:6.0,
            seg1.ts
            #EXTINF:2.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertEquals(expected, segments.decryptedPiecesPlaylist { "seg$it.ts" })
    }

    @Test
    fun aMalformedRangeLeavesItsUriAloneAndTheNextSegmentKeepsItsNumber() {
        val skipped = HlsSegments(playlist.replace("#EXT-X-BYTERANGE:32@48", "#EXT-X-BYTERANGE:x@48"))
        val uris = skipped.decryptedPiecesPlaylist { "seg$it.ts" }.lines().filter { !it.startsWith("#") }
        assertEquals(listOf("seg0.ts", "index.ts", "seg1.ts"), uris)
        assertEquals(2, skipped.all.size)
    }

    @Test
    fun aPlaylistWithoutByteRangesHasNoSegmentToRead() = runTest {
        assertNull(HlsSegments("#EXTM3U\nindex.ts\n").read(0, 48) { error("no segment to read") })
    }
}
