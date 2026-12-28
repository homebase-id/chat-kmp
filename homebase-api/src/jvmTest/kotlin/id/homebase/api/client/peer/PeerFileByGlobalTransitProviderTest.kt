package id.homebase.api.client.peer

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.PayloadTooLargeException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// The over-peer routes must stay the UnifiedV2 `PeerByGtid` paths — that is what odin-core's
// `V2DrivePeerQueryByGtidController` serves; the retired V1 `/transit/query/…` shape 404s.
//
// FakeFileOperationsProvider points the disk cache at a fixed /tmp path that outlives the test run,
// so every test that asserts on network behaviour mints a fresh gtid — a reused one would be served
// from a previous run's cache entry and never reach the engine.
class PeerFileByGlobalTransitProviderTest {

    private val peer = OdinId("author.example.com")
    private val driveId = Uuid.parse("11111111-1111-1111-1111-111111111111")
    private val key = "pst0mdi0"
    private val cdn = "https://cdn.ravenhosting.cloud"

    private fun keyHeader() = KeyHeader(
        iv = ByteArray(16) { 3 },
        aesKey = SecureByteArray(ByteArray(16) { 7 }),
    )

    private suspend fun provider(engine: MockEngine): PeerFileByGlobalTransitProvider {
        val cm = CredentialsManager()
        val creds = ApiCredentials.create(
            domain = OdinId("me.example.com"),
            clientAccessToken = "test-token",
            sharedSecret = SecureByteArray(ByteArray(16) { 1 }),
        )
        cm.storeCredentials(creds)
        cm.setActiveCredentials(creds)
        val http = HttpClient(engine)
        return PeerFileByGlobalTransitProvider(
            httpClient = http,
            credentialsManager = cm,
            driveFileHttpProvider = DriveFileHttpProvider(http, cm),
            driveCache = DriveFileProviderCached(http, cm, FakeFileOperationsProvider()),
        )
    }

    @Test
    fun payload_hitsV2ByGtidRoute_andReturnsPlaintextBytes() = runTest {
        val gtid = Uuid.random()
        var path: String? = null
        val bytes = byteArrayOf(1, 2, 3, 4)
        // payloadencrypted absent → decryptBytes returns the bytes untouched (the public-feed case).
        // 401 the edge so the read falls through to peer — the route under test here.
        val engine = MockEngine { request ->
            if (request.url.toString().startsWith("$cdn/")) {
                respond(ByteArray(0), HttpStatusCode.Unauthorized)
            } else {
                path = request.url.encodedPath
                respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            }
        }

        val result = provider(engine)
            .getPayloadOverPeerByGlobalTransitId(peer, driveId, gtid, key, keyHeader(), onDownloadProgress = null, lastModified = null)

        assertEquals(
            "/api/v2/peer/$peer/drives/$driveId/files/by-gtid/$gtid/payload/$key",
            path,
        )
        assertTrue(result != null && result.bytes.contentEquals(bytes), "plaintext bytes pass through")
    }

    @Test
    fun thumb_hitsV2ByGtidThumbRoute() = runTest {
        val gtid = Uuid.random()
        var path: String? = null
        val engine = MockEngine { request ->
            if (request.url.toString().startsWith("$cdn/")) {
                respond(ByteArray(0), HttpStatusCode.Unauthorized)
            } else {
                path = request.url.encodedPath
                respond(byteArrayOf(9), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/webp"))
            }
        }

        provider(engine).getThumbOverPeerByGlobalTransitId(
            peer, driveId, gtid, key, width = 320, height = 320, keyHeader = keyHeader(), lastModified = null,
        )

        assertEquals(
            "/api/v2/peer/$peer/drives/$driveId/files/by-gtid/$gtid/payload/$key/thumb/320/320",
            path,
        )
    }

    // A CDN-served payload carries the ciphertext and `payloadencrypted`, but no
    // `sharedsecretencryptedheader64` — the origin only mints that per authenticated request. The read
    // must therefore decrypt with the KeyHeader the caller already holds from its feed-drive row.
    @Test
    fun payload_encrypted_decryptsWithCallerKeyHeader_whenResponseCarriesNoKeyHeader() = runTest {
        val gtid = Uuid.random()
        val plaintext = "followed post media".encodeToByteArray()
        val cipher = keyHeader().encryptDataAes(plaintext)
        val engine = MockEngine {
            respond(
                cipher,
                HttpStatusCode.OK,
                headersOf("payloadencrypted", listOf("true")),
            )
        }

        val result = provider(engine)
            .getPayloadOverPeerByGlobalTransitId(peer, driveId, gtid, key, keyHeader(), onDownloadProgress = null, lastModified = null)

        assertTrue(
            result != null && result.bytes.contentEquals(plaintext),
            "caller-supplied KeyHeader decrypts a response with no key header",
        )
    }

    // The bug this fixes: every followed-post thumbnail was re-downloaded on every view because the
    // peer read bypassed the disk cache entirely.
    @Test
    fun thumb_secondRead_isServedFromCache_withoutASecondNetworkCall() = runTest {
        val gtid = Uuid.random()
        var networkCalls = 0
        val bytes = byteArrayOf(4, 5, 6)
        val engine = MockEngine {
            networkCalls++
            respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/webp"))
        }
        val provider = provider(engine)

        val first = provider.getThumbOverPeerByGlobalTransitId(
            peer, driveId, gtid, key, width = 320, height = 320, keyHeader = keyHeader(), lastModified = null,
        )
        val second = provider.getThumbOverPeerByGlobalTransitId(
            peer, driveId, gtid, key, width = 320, height = 320, keyHeader = keyHeader(), lastModified = null,
        )

        assertEquals(1, networkCalls, "second read served from disk cache")
        assertTrue(first != null && first.bytes.contentEquals(bytes))
        assertTrue(second != null && second.bytes.contentEquals(bytes))
    }

    @Test
    fun byFileId_secondThumbAndPayloadRead_areServedFromCache_andDecrypted() = runTest {
        val fileId = Uuid.random()
        val plaintext = "card photo".encodeToByteArray()
        val cipher = keyHeader().encryptDataAes(plaintext)
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            paths += request.url.encodedPath
            respond(cipher, HttpStatusCode.OK, headersOf("payloadencrypted", listOf("true")))
        }
        val p = provider(engine)

        repeat(2) {
            assertTrue(plaintext.contentEquals(p.payloadBytesByFileId(peer, driveId, fileId, key, keyHeader(), thumbSize = 1200, version = 5)))
            assertTrue(plaintext.contentEquals(p.payloadBytesByFileId(peer, driveId, fileId, key, keyHeader(), version = 5)))
        }

        val base = "/api/v2/peer/$peer/drives/$driveId/files/$fileId/payload/$key"
        assertEquals(listOf("$base/thumb/1200/1200", base), paths, "one network read each")
    }

    @Test
    fun byFileId_newVersion_isReadAgain() = runTest {
        val fileId = Uuid.random()
        var networkCalls = 0
        val versions = mutableListOf<String?>()
        val engine = MockEngine { request ->
            networkCalls++
            versions += request.url.parameters["lastModified"]
            respond(byteArrayOf(networkCalls.toByte()), HttpStatusCode.OK)
        }
        val p = provider(engine)

        p.payloadBytesByFileId(peer, driveId, fileId, key, KeyHeader.empty(), thumbSize = 1200, version = 1)
        p.payloadBytesByFileId(peer, driveId, fileId, key, KeyHeader.empty(), version = 1)
        val thumb = p.payloadBytesByFileId(peer, driveId, fileId, key, KeyHeader.empty(), thumbSize = 1200, version = 2)
        val payload = p.payloadBytesByFileId(peer, driveId, fileId, key, KeyHeader.empty(), version = 2)

        assertEquals(4, networkCalls)
        assertTrue(byteArrayOf(3).contentEquals(thumb))
        assertTrue(byteArrayOf(4).contentEquals(payload))
        assertEquals(listOf<String?>("1", "1", "2", "2"), versions, "a cache by address must not answer with the old one")
    }

    @Test
    fun byFileId_404_isNull() = runTest {
        val engine = MockEngine { respond(ByteArray(0), HttpStatusCode.NotFound) }
        assertNull(provider(engine).payloadBytesByFileId(peer, driveId, Uuid.random(), key, keyHeader(), thumbSize = 1200))
    }

    @Test
    fun payload_404_returnsNull() = runTest {
        val engine = MockEngine { respond(ByteArray(0), HttpStatusCode.NotFound) }
        assertNull(
            provider(engine)
                .getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null),
        )
    }

    // The typed throw is what `HomebaseImageLoader.fetchFullPayloadUncached` catches to keep the
    // already-rendered thumbnail.
    @Test
    fun payload_overRenderLimit_throwsPayloadTooLarge() = runTest {
        val oversized = PayloadSizePolicy.RENDER_LIMIT_BYTES + 1
        // MockEngine validates Content-Length against the body, so the oversized body has to be
        // real; sizeBytes == the advertised length proves the guard tripped on the header.
        val engine = MockEngine {
            respond(
                ByteArray(oversized.toInt()),
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentLength, oversized.toString()),
            )
        }

        val e = assertFailsWith<PayloadTooLargeException> {
            provider(engine)
                .getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null)
        }
        assertEquals(oversized, e.sizeBytes)
        assertEquals(PayloadSizePolicy.RENDER_LIMIT_BYTES, e.limitBytes)
    }

    @Test
    fun cdnIsUsedFromTheVeryFirstRead() = runTest {
        val urls = mutableListOf<String>()
        val engine = MockEngine { request ->
            urls += request.url.toString()
            respond(
                byteArrayOf(9),
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "image/jpeg"),
            )
        }

        provider(engine)
            .getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null)

        assertEquals(1, urls.size)
        assertTrue(urls[0].startsWith("$cdn/?forward="), "first read is CDN: ${urls[0]}")
        assertTrue(
            urls[0].contains("https%3A%2F%2F$peer%2Fapi%2Fv2%2Fdrives"),
            "CDN forwards to the author's host: ${urls[0]}",
        )
        assertTrue(urls[0].contains("by-gtid"), "CDN uses the by-gtid route: ${urls[0]}")
    }

    @Test
    fun cdnFailure_fallsBackToPeer_andTheHostIsNotProbedAgain() = runTest {
        val urls = mutableListOf<String>()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            urls += url
            when {
                // A host that does not share the worker's CDN token hard-401s.
                url.startsWith("$cdn/") ->
                    respond(ByteArray(0), HttpStatusCode.Unauthorized)
                else -> respond(
                    byteArrayOf(9),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "image/jpeg"),
                )
            }
        }
        val p = provider(engine)

        p.getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null)
        val viaFallback =
            p.getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null)
        p.getPayloadOverPeerByGlobalTransitId(peer, driveId, Uuid.random(), key, keyHeader(), onDownloadProgress = null, lastModified = null)

        assertTrue(viaFallback != null, "the peer fallback still returns the bytes")
        assertEquals(
            1,
            urls.count { it.startsWith("$cdn/") },
            "the host is probed once, then stays on peer: $urls",
        )
        assertEquals(
            3,
            urls.count { it.startsWith("https://me.example.com/") },
            "every read is still served, over peer: $urls",
        )
    }

    @Test
    fun streamPayloadDecrypted_oddSizedPayload_returnsExactBytes_overPeerOnly() = runTest {
        val gtid = Uuid.random()
        val plaintext = ByteArray(5_003) { (it % 251).toByte() }
        val cipher = keyHeader().encryptDataAes(plaintext)
        val urls = mutableListOf<String>()
        val engine = MockEngine { request ->
            urls += request.url.toString()
            respond(cipher, HttpStatusCode.OK, headersOf("payloadencrypted", listOf("true")))
        }
        val out = java.io.ByteArrayOutputStream()

        val found = provider(engine).streamPayloadDecrypted(peer, driveId, gtid, key, keyHeader()) { flow ->
            flow.collect { out.write(it) }
        }

        assertTrue(found)
        assertTrue(plaintext.contentEquals(out.toByteArray()), "exactly the original bytes, no padding")
        assertEquals(
            listOf("https://me.example.com/api/v2/peer/$peer/drives/$driveId/files/by-gtid/$gtid/payload/$key"),
            urls,
            "one whole-file peer read, no CDN",
        )
    }

    @Test
    fun streamPayloadDecrypted_plaintextPayload_isPassedThrough() = runTest {
        val plaintext = ByteArray(5_003) { (it % 251).toByte() }
        val engine = MockEngine { respond(plaintext, HttpStatusCode.OK, headersOf("payloadencrypted", listOf("false"))) }
        val out = java.io.ByteArrayOutputStream()

        val found = provider(engine).streamPayloadDecrypted(peer, driveId, Uuid.random(), key, KeyHeader.empty()) { flow ->
            flow.collect { out.write(it) }
        }

        assertTrue(found)
        assertTrue(plaintext.contentEquals(out.toByteArray()), "a public post's payload is not decrypted")
    }

    @Test
    fun streamPayloadDecrypted_404_isFalse_andConsumesNothing() = runTest {
        val engine = MockEngine { respond(ByteArray(0), HttpStatusCode.NotFound) }
        var consumed = false

        val found = provider(engine).streamPayloadDecrypted(peer, driveId, Uuid.random(), key, keyHeader()) { consumed = true }

        assertEquals(false, found)
        assertEquals(false, consumed)
    }
}
