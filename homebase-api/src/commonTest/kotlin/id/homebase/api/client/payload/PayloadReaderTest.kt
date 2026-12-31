package id.homebase.api.client.payload

import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.HomebaseApp
import kotlin.io.encoding.Base64
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.systemFileSystem
import id.homebase.api.video.videoAccess
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.InputProvider
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.uuid.Uuid
import okio.Path.Companion.toPath

/** Each read goes to our own drive by file id, or to the author's drive by global transit id, never the other. */
class PayloadReaderTest {

    private val driveId = Uuid.random()
    private val fileId = Uuid.random()
    private val globalTransitId = Uuid.random()
    private val peer = OdinId("sam.dotyou.cloud")
    private val key = "vid_payload"
    private val body = ByteArray(64) { it.toByte() }
    private var served = body
    private var cdnStatus = HttpStatusCode.OK
    private val events = mutableListOf<String>()

    private val own = PayloadLocation.Own(driveId, fileId)
    private val peers = PayloadLocation.Peer(PeerFileRef(peer, globalTransitId, app = null), driveId)

    private val requests = mutableListOf<String>()
    private val written = mutableMapOf<String, ByteArray>()

    private val cacheDir = "/tmp/payload-reader-test-${Uuid.random()}"

    // The web's in-memory file system refuses to delete the cache's open journal, and needs no cleanup.
    @AfterTest
    fun removeCache() {
        runCatching { systemFileSystem.deleteRecursively(cacheDir.toPath()) }
    }

    private val fileOps = object : FileOperationsProvider {
        override fun getCacheDirectory() = cacheDir
        override fun openFileInput(path: String): InputProvider = error("not used")
        override suspend fun readFileBytes(path: String): ByteArray = error("not used")
        override fun deleteTempFile(path: String) = false
        override fun getFileSize(path: String) = 0L
        override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
        override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
        override suspend fun writeStream(path: String, data: Flow<ByteArray>) {
            var all = ByteArray(0)
            data.collect { all += it }
            written[path] = all
        }
    }

    private suspend fun reader(): PayloadReader = payloadReaderOver(chatHttp(), signedInCredentials(), fileOps)

    private fun chatHttp(authorizations: MutableList<String?> = mutableListOf()): HttpClient {
        return HttpClient(MockEngine { request ->
            val url = request.url.toString().decodeURLQueryComponent()
            requests += url
            events += "GET $url"
            if (!request.url.host.startsWith("cdn.")) authorizations += request.headers[HttpHeaders.Authorization]
            if (request.url.host.startsWith("cdn.") && cdnStatus != HttpStatusCode.OK) {
                val error = "{\"error\":\"no\"}".encodeToByteArray()
                return@MockEngine respond(error, cdnStatus, headersOf(HttpHeaders.ContentLength to listOf("${error.size}")))
            }
            respond(
                served,
                HttpStatusCode.OK,
                headersOf("payloadencrypted" to listOf("false"), HttpHeaders.ContentLength to listOf("${served.size}")),
            )
        })
    }

    private suspend fun PayloadReader.readEverything(at: PayloadLocation) {
        assertContentEquals(body, bytes(at, key, KeyHeader.empty())?.bytes)
        thumb(at, key, KeyHeader.empty(), width = 320, height = 320)
        encryptedChunk(at, key, chunkStart = 0, chunkLength = 32)
        assertTrue(toFile(at, key, KeyHeader.empty(), "/out-${at::class.simpleName}.mp4", cache = true))
        assertContentEquals(body, written["/out-${at::class.simpleName}.mp4"])
        assertTrue(toFile(at, key, KeyHeader.empty(), "/preview-${at::class.simpleName}", cache = false))
        assertContentEquals(body, written["/preview-${at::class.simpleName}"])
    }

    @Test
    fun onlyAPostFromSomeoneWeFollowIsReadFromTheirDrive() {
        assertEquals(own, PayloadLocation.of(driveId, fileId, peer = null))
        assertEquals(peers, PayloadLocation.of(driveId, fileId, PeerFileRef(peer, globalTransitId, app = null)))
    }

    @Test
    fun ourOwnPayloadsAreReadFromOurDriveByFileId() = runTest {
        reader().readEverything(own)

        assertTrue(requests.all { "/drives/$driveId/files/$fileId/payload/$key" in it }, "$requests")
        assertTrue(requests.none { "by-gtid" in it || "/peer/" in it }, "$requests")
    }

    @Test
    fun aMiniAppsOwnDriveIsReadOnTheAppsSignInNotChats() = runTest {
        val appRequests = mutableListOf<String>()
        val appHttp = HttpClient(MockEngine { request ->
            appRequests += request.url.toString().decodeURLQueryComponent()
            respond(body, HttpStatusCode.OK, headersOf("payloadencrypted" to listOf("false"), HttpHeaders.ContentLength to listOf("${body.size}")))
        })
        val chatHttp = chatHttp()
        val chatCredentials = signedInCredentials()
        // One disk cache for every sign-in, as in the app (AppClient's providers share Chat's).
        val shared = DriveFileProviderCached(chatHttp, chatCredentials, fileOps)
        val appFiles = DriveFileProvider(appHttp, signedInCredentials(), shared)
        val reader = PayloadReader(
            DriveFileProvider(chatHttp, chatCredentials, shared),
            PeerFileByGlobalTransitProvider(chatHttp, chatCredentials, DriveFileHttpProvider(chatHttp, chatCredentials), shared),
            fileOps,
            appFiles = { drive -> appFiles.takeIf { drive == driveId } },
        )

        reader.readEverything(own)

        assertTrue(appRequests.isNotEmpty() && appRequests.all { "/drives/$driveId/files/$fileId/payload/$key" in it }, "$appRequests")
        assertTrue(requests.isEmpty(), "Chat's connection read nothing: $requests")
        reader.readEverything(PayloadLocation.Own(Uuid.random(), fileId))
        assertTrue(requests.isNotEmpty(), "another drive still reads on Chat's")
    }

    @Test
    fun aPeerReadNamingAnAppGoesOnThatAppsSignInAndOneNamingNoneOnChats() = runTest {
        val feedTokens = mutableListOf<String?>()
        val chatTokens = mutableListOf<String?>()
        val chatHttp = chatHttp(chatTokens)
        val chatCredentials = signedInCredentials()
        val shared = DriveFileProviderCached(chatHttp, chatCredentials, fileOps)
        val feed = AppSession(HomebaseApp("feed", Uuid.random())).apply {
            show(AppSignIns(OdinId("frodo.dotyou.cloud"), mapOf("feed" to AppSignIn("feed-token", Base64.encode(ByteArray(16) { 6 }), Base64.encode(ByteArray(32) { 7 })))))
        }
        val feedPeerFiles = AppClient(feed, chatHttp(feedTokens), fileOps, shared).peerFiles
        val reader = PayloadReader(
            DriveFileProvider(chatHttp, chatCredentials, shared),
            PeerFileByGlobalTransitProvider(chatHttp, chatCredentials, DriveFileHttpProvider(chatHttp, chatCredentials), shared),
            fileOps,
            appPeerFiles = { app -> feedPeerFiles.takeIf { app == "feed" } ?: error("no app $app") },
        )

        reader.readEverything(PayloadLocation.Peer(PeerFileRef(peer, globalTransitId, app = "feed"), driveId))

        assertTrue(feedTokens.isNotEmpty() && feedTokens.all { it == "Bearer feed-token" }, "$feedTokens")
        assertTrue(chatTokens.isEmpty(), "Chat's connection read nothing: $chatTokens")

        reader.readEverything(PayloadLocation.Peer(PeerFileRef(peer, Uuid.random(), app = null), driveId))

        assertTrue(chatTokens.isNotEmpty() && chatTokens.all { it == "Bearer token" }, "$chatTokens")
    }

    @Test
    fun aFollowedFilesCachedCopyIsReadWithoutTheAppsSignIn() = runTest {
        val chatHttp = chatHttp()
        val chatCredentials = signedInCredentials()
        val shared = DriveFileProviderCached(chatHttp, chatCredentials, fileOps)
        val feed = AppSession(HomebaseApp("feed", Uuid.random())).apply {
            show(AppSignIns(OdinId("frodo.dotyou.cloud"), mapOf("feed" to AppSignIn("feed-token", Base64.encode(ByteArray(16) { 6 }), Base64.encode(ByteArray(32) { 7 })))))
        }
        val feedPeerFiles = AppClient(feed, chatHttp(), fileOps, shared).peerFiles
        val reader = PayloadReader(
            DriveFileProvider(chatHttp, chatCredentials, shared),
            PeerFileByGlobalTransitProvider(chatHttp, chatCredentials, DriveFileHttpProvider(chatHttp, chatCredentials), shared),
            fileOps,
            appPeerFiles = { feedPeerFiles },
        )
        val followed = PayloadLocation.Peer(PeerFileRef(peer, globalTransitId, app = "feed"), driveId)
        reader.bytes(followed, key, KeyHeader.empty())
        reader.thumb(followed, key, KeyHeader.empty(), width = 320, height = 320)
        reader.encryptedChunk(followed, key, chunkStart = 0, chunkLength = 32)
        val fetched = requests.size

        feed.forget()

        assertContentEquals(body, reader.bytes(followed, key, KeyHeader.empty())?.bytes)
        assertNotNull(reader.thumb(followed, key, KeyHeader.empty(), width = 320, height = 320))
        assertNotNull(reader.encryptedChunk(followed, key, chunkStart = 0, chunkLength = 32))
        assertEquals(fetched, requests.size, "a cached copy went to the network: $requests")
    }

    @Test
    fun aFollowedPostsPayloadsAreReadFromTheAuthorsDriveByGlobalTransitId() = runTest {
        reader().readEverything(peers)

        assertTrue(requests.all { "$peer" in it && "/drives/$driveId/files/by-gtid/$globalTransitId/payload/$key" in it }, "$requests")
        assertTrue(requests.none { "$fileId" in it }, "$requests")
    }

    @Test
    fun thePreloaderLeavesAFollowedPostsPayloadsToThePlayer() = runTest {
        val reader = reader()

        reader.prefetch(peers, key)
        reader.prefetchChunk(peers, key, chunkStart = 0, chunkLength = 32)

        assertTrue(requests.isEmpty(), "$requests")
    }

    private suspend fun assertAnEditedImagesThumbIsReadAgain(at: PayloadLocation) {
        val reader = reader()
        served = byteArrayOf(1)
        reader.thumb(at, key, KeyHeader.empty(), width = 320, height = 320, lastModified = 1)
        served = byteArrayOf(2)

        val afterTheEdit = reader.thumb(at, key, KeyHeader.empty(), width = 320, height = 320, lastModified = 2)

        assertContentEquals(byteArrayOf(2), afterTheEdit?.bytes)
        // The CDN caches by URL: an edit must ask for a different one, or it serves the old thumb.
        assertTrue(requests.last().contains("lastModified=2"), "${requests.last()}")
        if (at is PayloadLocation.Peer) {
            cdnStatus = HttpStatusCode.Unauthorized
            reader.thumb(at, key, KeyHeader.empty(), width = 320, height = 320, lastModified = 3)
            assertTrue(requests.last().let { "/peer/" in it && "lastModified=3" in it }, "the author's server too: ${requests.last()}")
        }
    }

    private suspend fun assertAnEditedPayloadIsReadAgain(at: PayloadLocation) {
        val reader = reader()
        served = byteArrayOf(1)
        reader.bytes(at, key, KeyHeader.empty(), version = 1)
        served = byteArrayOf(2)

        assertContentEquals(byteArrayOf(2), reader.bytes(at, key, KeyHeader.empty(), version = 2)?.bytes)
        assertContentEquals(byteArrayOf(2), reader.bytes(at, key, KeyHeader.empty(), version = 2)?.bytes, "and keeps it")
        assertTrue(requests.last().contains("lastModified=2"), "${requests.last()}")
    }

    @Test
    fun anEditedPayloadOfOursIsReadAgain() = runTest { assertAnEditedPayloadIsReadAgain(own) }

    @Test
    fun anEditedPayloadOfAFollowedPostIsReadAgain() = runTest { assertAnEditedPayloadIsReadAgain(peers) }

    @Test
    fun anEditedImageOfOursShowsItsNewThumb() = runTest { assertAnEditedImagesThumbIsReadAgain(own) }

    @Test
    fun anEditedImageOfAFollowedPostShowsItsNewThumb() = runTest { assertAnEditedImagesThumbIsReadAgain(peers) }

    private suspend fun PayloadReader.progressReading(at: PayloadLocation): List<Float> {
        val seen = mutableListOf<Float>()
        bytes(at, key, KeyHeader.empty(), onProgress = { seen += it })
        return seen
    }

    @Test
    fun aDownloadReportsItsProgressWhereverItLives() = runTest {
        // Big enough to arrive in several reads, so progress moves before it ends.
        served = ByteArray(512 * 1024)
        val reader = reader()
        for (at in listOf(own, peers)) {
            val seen = reader.progressReading(at)
            assertTrue(seen.any { it > 0f && it < 1f }, "moving, $at: $seen")
            assertEquals(1f, seen.last(), "done, $at")
        }
        // The preloader's first-segment read, which only our drive's videos get.
        val segment = mutableListOf<Float>()
        reader.prefetchChunk(own, key, chunkStart = 0, chunkLength = served.size.toLong()) { segment += it }
        assertTrue(segment.any { it > 0f && it < 1f }, "moving: $segment")
        assertEquals(1f, segment.last(), "done")
    }

    @Test
    fun aFailedCdnReadReportsNoProgressBeforeTheAuthorsServerAnswers() = runTest {
        cdnStatus = HttpStatusCode.NotFound

        val progress = mutableListOf<Float>()
        reader().bytes(peers, key, KeyHeader.empty(), onProgress = { events += "progress"; progress += it })

        val peerRequest = events.indexOfFirst { it.startsWith("GET") && "/peer/" in it }
        assertTrue(peerRequest >= 0, "$events")
        assertTrue(events.take(peerRequest).none { it.startsWith("progress") }, "the CDN's error body isn't the download: $events")
        assertEquals(1f, progress.last())
    }

    @Test
    fun aFileReadForOnceIsNotKeptButOneForReplayIs() = runTest {
        val reader = reader()

        reader.toFile(own, key, KeyHeader.empty(), "/once", cache = false)
        reader.toFile(own, key, KeyHeader.empty(), "/again", cache = false)
        assertEquals(2, requests.size, "an uncached read downloads every time: $requests")

        reader.toFile(own, key, KeyHeader.empty(), "/play", cache = true)
        reader.toFile(own, key, KeyHeader.empty(), "/replay", cache = true)
        assertEquals(3, requests.size, "a cached read downloads once: $requests")
        assertContentEquals(body, written["/replay"])
    }

    @Test
    fun aPayloadKeyedByTheServerIsReadFromOurDrive() = runTest {
        reader().bytesWithServerKey(own, key)

        assertTrue(requests.single().contains("/drives/$driveId/files/$fileId/payload/$key"), "$requests")
    }

    @Test
    fun aPayloadKeyedByTheServerIsAskedForByItsVersion() = runTest {
        reader().bytesWithServerKey(own, key, version = 2)

        assertTrue(requests.single().contains("lastModified=2"), "$requests")
    }

    @Test
    fun aResendReadsOurPayloadAndThumbAsStored() = runTest {
        val reader = reader()

        val stored = reader.resendSource()
        assertContentEquals(body, stored.storedPayloadBytes(driveId, fileId, key))
        assertContentEquals(body, stored.storedThumbBytes(driveId, fileId, key, width = 320, height = 320, lastModified = null))

        assertEquals(2, requests.size, "$requests")
        assertTrue(requests[0].endsWith("/drives/$driveId/files/$fileId/payload/$key"), requests[0])
        assertTrue("/drives/$driveId/files/$fileId/payload/$key/thumb" in requests[1] && "320" in requests[1], requests[1])
    }

    @Test
    fun aVideoAccessReadsTheLocationItWasMadeFor() = runTest {
        reader().videoAccess(peers).getPayloadBytesDecrypted(Uuid.random(), Uuid.random(), key, KeyHeader.empty())

        assertTrue(requests.single().contains("by-gtid/$globalTransitId"), "$requests")
    }
}
