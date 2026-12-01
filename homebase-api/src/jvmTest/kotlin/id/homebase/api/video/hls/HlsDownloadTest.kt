package id.homebase.api.video.hls

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.TestTempDirs
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.payload.payloadReaderOver
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.video.isHlsVideo
import id.homebase.api.video.playableContentType
import id.homebase.api.video.playableFileName
import id.homebase.api.video.VideoMetadata
import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadDownloadService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import id.homebase.api.crypto.AesCbc
import id.homebase.api.image.readU16
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import okio.FileSystem

/**
 * A received HLS video saved to the gallery, end to end: our segmenter's encrypted payload, served as the server
 * stores it, through the real DriveFileProvider download and decrypt, remuxed, and compared with the source.
 */
class HlsDownloadTest {
    private val cache = TestTempDirs.dir("hls-download").toFile()
    private val tsUses = mutableListOf<String>()
    private val fileOps = object : OkioFileOperationsProvider(FileSystem.SYSTEM, cache.absolutePath) {
        override fun readFileAsFlow(path: String, chunkSize: Int) = super.readFileAsFlow(path, chunkSize).also { if (path.endsWith(".ts")) tsUses += "read $path" }

        override suspend fun writeStream(path: String, data: Flow<ByteArray>) {
            if (path.endsWith(".ts")) tsUses += "write $path"
            super.writeStream(path, data)
        }

        override suspend fun writeDownload(path: String, data: Flow<ByteArray>) {
            if (path.endsWith(".ts")) tsUses += "write $path"
            super.writeDownload(path, data)
        }
    }
    private val keyHeader = KeyHeader(Random.nextBytes(16), SecureByteArray(Random.nextBytes(16)))
    private val clients = mutableListOf<HttpClient>()

    @AfterTest
    fun tearDown() {
        clients.forEach { it.close() }
        cache.deleteRecursively()
    }

    @Test
    fun aSavedHlsVideoIsTheSourceSampleForSample() = runTest { check("moov_first.mp4") }

    @Test
    fun aSourceWithItsIndexLastToo() = runTest { check("moov_last.mp4") }

    // Our segmenter starts every segment with the program tables, which a whole-stream decrypt garbles harmlessly;
    // another segmenter's segment may start straight with video, which it can't afford to lose.
    @Test
    fun segmentsThatStartWithVideoAreSavedWhole() = runTest {
        val source = hlsFixture(cache, "moov_first.mp4")
        val segmented = assertNotNull(HlsSegmenter.segmentAndEncrypt(fileOps, source.absolutePath, keyHeader))
        val (stored, playlist) = withoutLaterTables(File(segmented.segmentsPath).readBytes(), File(segmented.playlistPath).readText())

        val mp4 = File(cache, "saved.mp4")
        assertWholePackets {
            assertTrue(server(stored).downloadHlsAsMp4(PayloadLocation.Own(DRIVE, FILE), "chat_web0", keyHeader, mp4.absolutePath, cache = false, playlist = playlist))
        }
        assertSameMedia(fileOps, source, mp4)
    }

    @Test
    fun aPlaylistThatCantBeReadStillLetsTheVideoBeSaved() = runTest {
        val source = hlsFixture(cache, "moov_first.mp4")
        val segmented = assertNotNull(HlsSegmenter.segmentAndEncrypt(fileOps, source.absolutePath, keyHeader))
        val payload = PayloadDescriptor(key = "chat_web0", contentType = "video/mp2t", descriptorContent = currentDescriptor())
        val service = PayloadDownloadService(server(File(segmented.segmentsPath).readBytes(), playlist = null), fileOps)
        val (exported, warnings) = withWarnings { service.exportPlayable(DRIVE, FILE, payload, keyHeader, ExportDestination.ShareOutbound(".ts")) }
        assertTrue(warnings.any { "can't be read" in it }, warnings.toString())
        assertSameMedia(fileOps, source, File(assertNotNull(exported)))
    }

    @Test
    fun aPlaylistThatDoesntMatchThePayloadStillLetsTheVideoBeSaved() = runTest {
        val source = hlsFixture(cache, "moov_first.mp4")
        val segmented = assertNotNull(HlsSegmenter.segmentAndEncrypt(fileOps, source.absolutePath, keyHeader))
        val ranges = HlsSegments(File(segmented.playlistPath).readText()).all
        // The first range runs 16 bytes into the second segment, so it ends on no pad.
        val shifted = File(segmented.playlistPath).readText()
            .replace("#EXT-X-BYTERANGE:${ranges[0].length}@0", "#EXT-X-BYTERANGE:${ranges[0].length + 16}@0")
            .replace("#EXT-X-BYTERANGE:${ranges[1].length}@${ranges[1].offset}", "#EXT-X-BYTERANGE:${ranges[1].length - 16}@${ranges[1].offset + 16}")
        assertTrue(HlsSegments(shifted).streamable)
        val mp4 = File(cache, "saved.mp4")
        val (saved, warnings) = withWarnings {
            server(File(segmented.segmentsPath).readBytes()).downloadHlsAsMp4(PayloadLocation.Own(DRIVE, FILE), "chat_web0", keyHeader, mp4.absolutePath, cache = false, playlist = shifted)
        }
        assertTrue(saved)
        assertTrue(warnings.any { "doesn't match" in it }, warnings.toString())
        assertSameMedia(fileOps, source, mp4)
    }

    private fun currentDescriptor() = DescriptorContentV1(kind = DescriptorContentV1.Kind.VIDEO)
        .withVideo(VideoMetadata(mimeType = "video/mp2t", isSegmented = true), original = false, playlistKey = PLAYLIST_KEY).encode()

    /** [stored] re-cut so every segment after the first starts with video: its PAT and PMT dropped, re-encrypted alone. */
    private suspend fun withoutLaterTables(stored: ByteArray, playlist: String): Pair<ByteArray, String> {
        val out = ByteArrayOutputStream()
        val ranges = HlsSegments(playlist).all.mapIndexed { index, segment ->
            var plain = AesCbc.decrypt(stored.copyOfRange(segment.offset.toInt(), segment.end.toInt()), keyHeader.aesKey, segment.iv)
            if (index > 0) {
                assertEquals(listOf(0, 0x1000), listOf(pid(plain, 0), pid(plain, 188)), "segment $index starts with its PAT and PMT")
                plain = plain.copyOfRange(2 * 188, plain.size)
            }
            val cipher = AesCbc.encrypt(plain, keyHeader.aesKey, segment.iv)
            "#EXT-X-BYTERANGE:${cipher.size}@${out.size()}".also { out.write(cipher) }
        }
        assertTrue(ranges.size > 2, "several segments, so boundaries are crossed")
        var next = 0
        return out.toByteArray() to playlist.lines().joinToString("\n") { if (it.startsWith("#EXT-X-BYTERANGE:")) ranges[next++] else it }
    }

    private fun pid(ts: ByteArray, at: Int) = readU16(ts, at + 1, little = false) and 0x1FFF

    @Test
    fun anHlsVideoIsExportedAsAnMp4WhateverTheAskedSuffix() = runTest {
        val source = hlsFixture(cache, "moov_first.mp4")
        val segmented = assertNotNull(HlsSegmenter.segmentAndEncrypt(fileOps, source.absolutePath, keyHeader))
        val current = currentDescriptor()
        val descriptors = listOf(current, """{"mimeType":"video/mp2t","isSegmented":true}""")
        for (descriptor in descriptors) {
            val payload = PayloadDescriptor(key = "chat_web0", contentType = "video/mp2t", descriptorContent = descriptor)
            assertTrue(payload.isHlsVideo, descriptor)
            assertEquals("video/mp4", payload.playableContentType)
            assertEquals("clip.mp4", payload.playableFileName("clip.mov"))
            assertEquals("video.mp4", payload.playableFileName(null))

            val service = PayloadDownloadService(server(File(segmented.segmentsPath).readBytes(), File(segmented.playlistPath).readText()), fileOps)
            val export = suspend { assertNotNull(service.exportPlayable(DRIVE, FILE, payload, keyHeader, ExportDestination.ShareOutbound(".ts"))) }
            // The current format's playlist is a payload of its own; the older descriptor names none, so it decrypts as one stream.
            val exported = if (descriptor == current) assertWholePackets { export() } else export()
            assertTrue(exported.endsWith(".mp4"), exported)
            assertSameMedia(fileOps, source, File(exported))
        }
    }

    @Test
    fun aVideoThatIsntHlsKeepsItsTypeAndName() {
        val payload = PayloadDescriptor(key = "chat_web0", contentType = "video/mp4", descriptorContent = """{"mimeType":"video/mp4","isSegmented":false}""")
        assertFalse(payload.isHlsVideo)
        assertEquals("video/mp4", payload.playableContentType)
        assertEquals("clip.mov", payload.playableFileName("clip.mov"))
        assertFalse(PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg").isHlsVideo)
    }

    private suspend fun check(name: String) {
        val source = hlsFixture(cache, name)
        val segmented = assertNotNull(HlsSegmenter.segmentAndEncrypt(fileOps, source.absolutePath, keyHeader))
        assertTrue(File(segmented.playlistPath).readText().split("#EXTINF").size > 2, "several segments, so boundaries are crossed")
        val stored = File(segmented.segmentsPath).readBytes()

        tsUses.clear() // the fixture's own segmenting writes one
        val playlist = File(segmented.playlistPath).readText()
        val mp4 = File(cache, "saved.mp4")
        assertWholePackets {
            assertTrue(server(stored).downloadHlsAsMp4(PayloadLocation.Own(DRIVE, FILE), "chat_web0", keyHeader, mp4.absolutePath, cache = false, playlist = playlist))
        }
        assertSameMedia(fileOps, source, mp4)
        // Without a playlist it decrypts as one stream, and the remux skips the junk at each boundary.
        val fallback = File(cache, "fallback.mp4")
        assertTrue(server(stored).downloadHlsAsMp4(PayloadLocation.Own(DRIVE, FILE), "chat_web0", keyHeader, fallback.absolutePath, cache = false, playlist = null))
        assertSameMedia(fileOps, source, fallback)
        assertEquals(emptyList(), tsUses, "the download is remuxed as it arrives, with no .ts written or read")
    }

    /** [block]'s result and the save's warnings while it ran. */
    private suspend fun <T> withWarnings(block: suspend () -> T): Pair<T, List<String>> {
        val warnings = Collections.synchronizedList(mutableListOf<String>())
        val before = Logger.config.logWriterList
        Logger.setLogWriters(listOf(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (severity >= Severity.Warn && tag in setOf("HlsSave", "TsToMp4")) warnings += message
            }
        }))
        return try {
            block() to warnings.toList()
        } finally {
            Logger.setLogWriters(before)
        }
    }

    /** Runs [block], failing if the save had to decrypt as one stream or skip bytes to find whole TS packets. */
    private suspend fun <T> assertWholePackets(block: suspend () -> T): T =
        withWarnings(block).also { (_, warnings) -> assertEquals(emptyList(), warnings) }.first

    /** A reader whose server holds [stored]: whole, or the byte range a request asks for; and [playlist] as [PLAYLIST_KEY], or a 404. */
    private suspend fun server(stored: ByteArray, playlist: String? = null): PayloadReader {
        val encryptedPlaylist = playlist?.let { AesCbc.encrypt(it.encodeToByteArray(), keyHeader.aesKey, keyHeader.iv) }
        val credentials = CredentialsManager().also {
            it.setActiveCredentials(ApiCredentials.create(OdinId("frodobaggins.me"), "t", SecureByteArray(ByteArray(32) { 1 })))
        }
        val http = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/$PLAYLIST_KEY")) {
                return@MockEngine encryptedPlaylist?.let { respond(it, HttpStatusCode.OK, headersOf("payloadencrypted" to listOf("true"))) }
                    ?: respond(ByteArray(0), HttpStatusCode.NotFound)
            }
            val range = request.headers["Range"]?.removePrefix("bytes=")?.split("-")
            val from = range?.getOrNull(0)?.toIntOrNull() ?: 0
            val to = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(stored.size) ?: stored.size
            respond(
                content = stored.copyOfRange(from, to),
                status = if (range == null) HttpStatusCode.OK else HttpStatusCode.PartialContent,
                headers = headersOf(
                    "payloadencrypted" to listOf("true"),
                    "Content-Range" to listOf("bytes $from-${to - 1}/${stored.size}"),
                ),
            )
        }).also { clients += it }
        return payloadReaderOver(http, credentials, fileOps)
    }

    private companion object {
        val DRIVE = Uuid.parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val FILE = Uuid.parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        const val PLAYLIST_KEY = "pls_0001"
    }
}
