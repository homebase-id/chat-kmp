package id.homebase.chat.widget.video

import com.sun.net.httpserver.HttpServer
import id.homebase.api.video.hls.HlsSegments
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class LocalHlsServerJvmTest {

    // Stored sizes 48 and 32, padding included; decrypted, each is shorter.
    private val segments = HlsSegments(
        """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x00
        #EXTINF:6.0,
        #EXT-X-BYTERANGE:48@0
        index.ts
        #EXTINF:2.0,
        #EXT-X-BYTERANGE:32@48
        index.ts
        #EXT-X-ENDLIST
        """.trimIndent(),
    )
    private val decrypted = listOf(ByteArray(35) { it.toByte() }, ByteArray(17) { (100 + it).toByte() })
    private val server: HttpServer = startLocalHlsServer(segments) { decrypted[segments.all.indexOf(it)] }

    @AfterTest
    fun tearDown() {
        server.stop(0)
    }

    private fun <T> get(name: String, range: String? = null, block: (HttpURLConnection) -> T): T {
        val connection = URI(server.playlistUrl(name)).toURL().openConnection() as HttpURLConnection
        try {
            range?.let { connection.setRequestProperty("Range", it) }
            return block(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun body(connection: HttpURLConnection) = connection.inputStream.readBytes()

    @Test
    fun bindsLoopbackOnly() {
        assertTrue(server.address.address.isLoopbackAddress, "bound to ${server.address}")
    }

    @Test
    fun thePlaylistPromisesNoByteRangesAndEachPieceIsServedWholeAtItsOwnUri() {
        val playlist = get(HLS_PLAYLIST_NAME) { assertEquals(200, it.responseCode); body(it).decodeToString() }
        assertTrue("#EXT-X-BYTERANGE" !in playlist && "#EXT-X-KEY" !in playlist, playlist)
        val uris = playlist.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(listOf("seg0.ts", "seg1.ts"), uris)
        uris.forEachIndexed { n, uri ->
            get(uri) {
                assertEquals(200, it.responseCode)
                assertEquals(decrypted[n].size.toLong(), it.contentLengthLong)
                assertNull(it.getHeaderField("Content-Range"))
                assertContentEquals(decrypted[n], body(it))
            }
        }
    }

    @Test
    fun aRangeIsReadWithinTheDecryptedPiece() {
        get("seg0.ts", "bytes=10-") {
            assertEquals(206, it.responseCode)
            assertEquals("bytes 10-34/35", it.getHeaderField("Content-Range"))
            assertContentEquals(decrypted[0].copyOfRange(10, 35), body(it))
        }
        get("seg1.ts", "bytes=0-99") {
            assertEquals(206, it.responseCode)
            assertEquals("bytes 0-16/17", it.getHeaderField("Content-Range"))
            assertEquals(17, body(it).size)
        }
        get("seg1.ts", "bytes=17-") {
            assertEquals(416, it.responseCode)
            assertEquals("bytes */17", it.getHeaderField("Content-Range"))
        }
    }

    @Test
    fun aSegmentThePlaylistDoesNotNameIsNotFound() {
        get("seg2.ts") { assertEquals(404, it.responseCode) }
        get("index.ts") { assertEquals(404, it.responseCode) }
    }

    @Test
    fun aFailedReadIsAServerError() {
        val failing = startLocalHlsServer(segments) { null }
        try {
            val connection = URI(failing.playlistUrl("seg0.ts")).toURL().openConnection() as HttpURLConnection
            assertEquals(500, connection.responseCode)
            connection.disconnect()
        } finally {
            failing.stop(0)
        }
    }

    @Test
    fun refusesConnectionsOnNonLoopbackInterfaces() {
        val lanAddresses = NetworkInterface.networkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
        assumeTrue("no non-loopback interface on this host", lanAddresses.isNotEmpty())
        for (address in lanAddresses) {
            assertFailsWith<IOException>("accepted on $address") {
                Socket().use { it.connect(InetSocketAddress(address, server.address.port), 1_000) }
            }
        }
    }
}
