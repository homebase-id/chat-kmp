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

/** A range of an encrypted payload decrypts to the same bytes as the whole payload does, on our drive and a peer's. */
class EncryptedRangeReadTest {

    private val keyHeader = KeyHeader(iv = ByteArray(16) { 3 }, aesKey = SecureByteArray(ByteArray(16) { 7 }))
    private val plain = ByteArray(100) { (it * 7 + 1).toByte() }
    private val cacheDir = "/tmp/encrypted-range-test-${Uuid.random()}"

    // The web's in-memory file system refuses to delete the cache's open journal, and needs no cleanup.
    @AfterTest
    fun removeCache() {
        runCatching { systemFileSystem.deleteRecursively(cacheDir.toPath()) }
    }

    /**
     * A server holding [plain] encrypted at byte [base] of the payload. Past 0, the block before it stands in for
     * everything earlier, which is all a range read from [base] can need: no test has to store 4 GiB.
     */
    private suspend fun readerServing(base: Long): PayloadReader {
        val before = ByteArray(16) { (0xA0 + it).toByte() }
        val stored = if (base == 0L) AesCbc.encrypt(plain, keyHeader.aesKey, keyHeader.iv) else before + AesCbc.encrypt(plain, keyHeader.aesKey, before)
        val storedFrom = if (base == 0L) 0L else base - 16
        val size = storedFrom + stored.size

        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "token", SecureByteArray(ByteArray(16) { 5 })))
        val http = HttpClient(MockEngine { request ->
            // Every ranged route takes a start and a length in its path; on our drive the Range header wins, as in odin-core.
            val (start, length) = request.url.encodedPath.split("/").takeLast(2).map { it.toLong() }
            val range = request.headers[HttpHeaders.Range]
            val (from, toInclusive) = if (range != null) {
                val (a, b) = range.removePrefix("bytes=").split("-")
                a.toLong() to (b.toLongOrNull() ?: (size - 1))
            } else {
                start to (start + length - 1)
            }
            val end = minOf(toInclusive, size - 1)
            check(from >= storedFrom) { "read from $from, before the stored bytes at $storedFrom" }
            val body = stored.copyOfRange((from - storedFrom).toInt(), (end + 1 - storedFrom).toInt())
            respond(
                body,
                HttpStatusCode.PartialContent,
                headersOf(
                    "payloadencrypted" to listOf("true"),
                    HttpHeaders.ContentLength to listOf("${body.size}"),
                    HttpHeaders.ContentRange to listOf("bytes $from-$end/$size"),
                ),
            )
        })
        return payloadReaderOver(http, credentials, FakeFileOperationsProvider("$cacheDir/${Uuid.random()}"))
    }

    private val own = PayloadLocation.Own(Uuid.random(), Uuid.random())
    private val peers = PayloadLocation.Peer(PeerFileRef(OdinId("sam.dotyou.cloud"), Uuid.random()), Uuid.random())

    private suspend fun assertRangeReads(base: Long, chunkStart: Long, chunkLength: Long?, expected: ByteArray) {
        val reader = readerServing(base)
        // Twice each: the second read comes from the chunk cache, which keeps no response headers.
        for (at in listOf(own, peers, own, peers)) {
            val read = reader.bytes(at, "vid", keyHeader, chunkStart = chunkStart, chunkLength = chunkLength)?.bytes
            assertContentEquals(expected, read, "${at::class.simpleName} read of $chunkStart+$chunkLength")
        }
    }

    @Test
    fun aRangeStartingInsideTheFirstBlockStartsWhereItWasAskedTo() = runTest {
        assertRangeReads(base = 0, chunkStart = 5, chunkLength = 40, expected = plain.copyOfRange(5, 45))
        assertRangeReads(base = 0, chunkStart = 20, chunkLength = 40, expected = plain.copyOfRange(20, 60))
    }

    @Test
    fun aRangeReachingTheEndLeavesOutThePadding() = runTest {
        assertRangeReads(base = 0, chunkStart = 32, chunkLength = null, expected = plain.copyOfRange(32, plain.size))
    }

    @Test
    fun aRangeStartingAtAMultipleOf4GiBIsDecryptedFromTheBlockBeforeIt() = runTest {
        assertRangeReads(base = 1L shl 32, chunkStart = 1L shl 32, chunkLength = 40, expected = plain.copyOfRange(0, 40))
    }
}
