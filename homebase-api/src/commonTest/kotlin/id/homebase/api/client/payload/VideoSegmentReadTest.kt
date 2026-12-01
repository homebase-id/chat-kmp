package id.homebase.api.client.payload

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.file.systemFileSystem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.uuid.Uuid
import okio.Path.Companion.toPath

/**
 * A video is stored as HlsSegmenter and ffmpeg's -hls_key_info_file write it: each segment encrypted on its own under
 * the payload's key and IV, one after another, and the playlist addresses each by its byte range. Every player reads
 * a segment by that range, from our drive or a peer's.
 */
class VideoSegmentReadTest {

    private val keyHeader = KeyHeader(iv = ByteArray(16) { 3 }, aesKey = SecureByteArray(ByteArray(16) { 7 }))
    private val segments = listOf(100, 70, 45).map { size -> ByteArray(size) { (it * 11 + size).toByte() } }
    private val cacheDir = "/tmp/video-segment-test-${Uuid.random()}"

    // The web's in-memory file system refuses to delete the cache's open journal, and needs no cleanup.
    @AfterTest
    fun removeCache() {
        runCatching { systemFileSystem.deleteRecursively(cacheDir.toPath()) }
    }

    private class Video(val stored: ByteArray, val ranges: List<LongRange>)

    /** The segments stored from byte [base] of the payload; [encrypted] false stores them in the clear. */
    private suspend fun video(base: Long = 0, encrypted: Boolean = true): Video {
        val parts = if (encrypted) segments.map { AesCbc.encrypt(it, keyHeader.aesKey, keyHeader.iv) } else segments
        val ranges = parts.runningFold(base) { at, part -> at + part.size }.zipWithNext { a, b -> a until b }
        return Video(parts.reduce(ByteArray::plus), ranges)
    }

    /** A server holding [video] from its first segment's start; nothing before it is ever asked for. */
    private suspend fun readerServing(video: Video, encrypted: Boolean = true): PayloadReader {
        val storedFrom = video.ranges.first().first
        val size = storedFrom + video.stored.size
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "token", SecureByteArray(ByteArray(16) { 5 })))
        val http = HttpClient(MockEngine { request ->
            // Every ranged route takes a start and a length in its path; 0 is odin-core's "to the end".
            val (start, length) = request.url.encodedPath.split("/").takeLast(2).map { it.toLong() }
            check(request.headers[HttpHeaders.Range] == null) { "a segment is read by its route, not widened by a Range header" }
            val end = if (length == 0L) size else minOf(start + length, size)
            check(start >= storedFrom) { "read from $start, before the stored bytes at $storedFrom" }
            val body = video.stored.copyOfRange((start - storedFrom).toInt(), (end - storedFrom).toInt())
            respond(
                body,
                HttpStatusCode.PartialContent,
                headersOf(
                    "payloadencrypted" to listOf("$encrypted"),
                    HttpHeaders.ContentLength to listOf("${body.size}"),
                    HttpHeaders.ContentRange to listOf("bytes $start-${end - 1}/$size"),
                ),
            )
        })
        return payloadReaderOver(http, credentials, FakeFileOperationsProvider("$cacheDir/${Uuid.random()}"))
    }

    private val own = PayloadLocation.Own(Uuid.random(), Uuid.random())
    private val peers = PayloadLocation.Peer(PeerFileRef(OdinId("sam.dotyou.cloud"), Uuid.random()), Uuid.random())

    // Twice each: the second read comes from the chunk cache.
    private val everywhereTwice = listOf(own, peers, own, peers)

    private suspend fun assertSegmentsDecrypt(video: Video, encrypted: Boolean = true) {
        val reader = readerServing(video, encrypted)
        for (at in everywhereTwice) {
            video.ranges.forEachIndexed { i, range ->
                val read = reader.segment(at, "vid", keyHeader, chunkStart = range.first, chunkLength = range.last - range.first + 1)
                assertContentEquals(segments[i], read, "${at::class.simpleName} segment $i")
            }
        }
    }

    @Test
    fun eachSegmentOfAVideoDecryptsToTheSegmentThatWasEncrypted() = runTest {
        assertSegmentsDecrypt(video())
    }

    @Test
    fun aSegmentPast4GiBDecryptsAsWell() = runTest {
        assertSegmentsDecrypt(video(base = 1L shl 32))
    }

    @Test
    fun aVideoStoredInTheClearReadsAsStored() = runTest {
        assertSegmentsDecrypt(video(encrypted = false), encrypted = false)
    }

    @Test
    fun eachSegmentOfAVideoReadsAsStoredForAPlayerThatDecryptsIt() = runTest {
        val video = video()
        val reader = readerServing(video)
        for (at in everywhereTwice) {
            video.ranges.forEachIndexed { i, range ->
                val read = reader.encryptedChunk(at, "vid", chunkStart = range.first, chunkLength = range.last - range.first + 1)
                assertContentEquals(video.stored.copyOfRange(range.first.toInt(), range.last.toInt() + 1), read, "${at::class.simpleName} segment $i")
            }
        }
    }
}
