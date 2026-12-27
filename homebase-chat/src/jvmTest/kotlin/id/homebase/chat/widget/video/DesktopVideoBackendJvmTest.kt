package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.foundation.layout.fillMaxSize
import com.sun.net.httpserver.HttpServer
import id.homebase.api.video.hls.HlsSegments
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/**
 * Fixtures are 4 s, 320x240: 1 s each of red, lime, blue, yellow, so the colour at the centre of
 * the rendered Compose frame says which second of the clip is on screen.
 */
class DesktopVideoBackendJvmTest {

    private enum class Seg { BLANK, RED, LIME, BLUE, YELLOW, OTHER }

    private val fixtures = File(javaClass.classLoader.getResource("spike-video/h264.mp4")!!.toURI()).parentFile
    private var server: HttpServer? = null
    private val segmentRequests = Collections.synchronizedList(mutableListOf<String>())

    @BeforeTest
    fun onlyOnMac() {
        assumeTrue(System.getProperty("os.name").lowercase().contains("mac"))
    }

    private val defaultNativeLibraryLoad = nativeLibraryLoad
    private val defaultNativeBackendAvailable = nativeBackendAvailable

    @AfterTest
    fun stopServer() {
        server?.stop(0)
        nativeLibraryLoad = defaultNativeLibraryLoad
        nativeBackendAvailable = defaultNativeBackendAvailable
    }

    @Test
    fun h264Mp4File() = playsThroughChooser(File(fixtures, "h264.mp4").absolutePath)

    @Test
    fun hevcMovFile() = playsThroughChooser(File(fixtures, "hevc.mov").absolutePath)

    @Test
    fun h264HlsOverLocalhost() {
        val port = startHlsServer(File(fixtures, "hls"))
        playsThroughChooser("http://localhost:$port/index.m3u8")
        assertTrue(segmentRequests.isNotEmpty(), "AVPlayer never requested a segment")
    }

    @Test
    fun hlsWhoseStoredRangesIncludePaddingPlaysOnNative() {
        val port = startHlsServer(File(fixtures, "hls"), padded = true)
        playsThroughChooser("http://localhost:$port/$HLS_PLAYLIST_NAME")
    }

    @Test
    fun portraitHlsKeepsTrueAspect() {
        val port = startHlsServer(File(fixtures, "hls-portrait"))
        val firstFrame = AtomicBoolean(false)
        scene({
            DesktopVideoPlayer(
                videoPath = "http://localhost:$port/index.m3u8",
                aspectRatio = 180f / 320f,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                onFirstFrameRendered = { firstFrame.set(true) },
            )
        }) { scene ->
            awaitTrue(scene, 10_000) { firstFrame.get() }
            awaitTrue(scene, 2_000) { centreSeg(scene) != Seg.BLANK }
            val px = render(scene)
            val drawn = (0 until px.width).count { classify(px[it, px.height / 4]) != Seg.BLANK }
            assertTrue(drawn in 125..145, "portrait HLS drawn $drawn px wide, expected ~135")
            assertEquals(Seg.RED, classify(px[px.width / 2, px.height / 4]))
            assertEquals(Seg.BLUE, classify(px[px.width / 2, px.height * 3 / 4]))
        }
    }

    @Test
    fun clipRangeLoopsWithinStartAndEnd() {
        val positions = Collections.synchronizedList(mutableListOf<Long>())
        val firstFrame = AtomicBoolean(false)
        scene({
            DesktopVideoPlayer(
                videoPath = File(fixtures, "h264.mp4").absolutePath,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                clipStartMs = 1_000,
                clipEndMs = 2_000,
                muted = true,
                onPositionMs = { positions += it },
                onFirstFrameRendered = { firstFrame.set(true) },
            )
        }) { scene ->
            awaitTrue(scene, 10_000) { firstFrame.get() }
            val deadline = System.currentTimeMillis() + 4_500
            while (System.currentTimeMillis() < deadline) { render(scene); Thread.sleep(16) }
            val seen = positions.toList()
            assertTrue(seen.isNotEmpty() && seen.max() < 2_300, "clip overshot its end: max=${seen.maxOrNull()}")
            assertTrue(seen.count { it in 1_000..2_100 } > 20, "position never stayed inside the clip")
        }
    }

    @Test
    fun reportsEndedKeepsLastFrameAndReplays() {
        val ended = AtomicInteger(0)
        val token = mutableIntStateOf(0)
        scene({
            DesktopVideoPlayer(
                videoPath = File(fixtures, "h264.mp4").absolutePath,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                muted = true,
                onEnded = { ended.incrementAndGet() },
                replayToken = token.intValue,
            )
        }) { scene ->
            awaitTrue(scene, 12_000) { ended.get() == 1 }
            assertEquals(Seg.YELLOW, centreSeg(scene), "last frame should stay on screen")
            token.intValue = 1
            awaitTrue(scene, 3_000) { centreSeg(scene) == Seg.RED }
        }
    }

    @Test
    fun garbageFileRaisesUnplayableWithinWatchdog() {
        val garbage = File.createTempFile("garbage", ".mp4").apply {
            writeBytes(ByteArray(64 * 1024) { (it * 31).toByte() }); deleteOnExit()
        }
        val unplayable = AtomicBoolean(false)
        val first = AtomicBoolean(false)
        scene({
            NativeAvPlayer(
                videoPath = garbage.absolutePath,
                aspectRatio = null,
                modifier = Modifier.fillMaxSize(),
                onFirstFrameRendered = { first.set(true) },
                onUnplayable = { unplayable.set(true) },
                watchdogMs = 2_000,
            )
        }) { scene ->
            awaitTrue(scene, 8_000) { unplayable.get() }
            assertFalse(first.get(), "garbage must not report a first frame")
        }
    }

    @Test
    fun missingFileRaisesUnplayableImmediately() {
        val unplayable = AtomicBoolean(false)
        scene({
            NativeAvPlayer(
                videoPath = "/nonexistent/clip.mp4",
                aspectRatio = null,
                modifier = Modifier.fillMaxSize(),
                onUnplayable = { unplayable.set(true) },
            )
        }) { scene -> awaitTrue(scene, 3_000) { unplayable.get() } }
    }

    @Test
    fun loadFailureGoesStraightToVlcWithoutUncaughtThrowable() {
        val uncaught = Collections.synchronizedList(mutableListOf<Throwable>())
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            nativeLibraryLoad = { throw UnsatisfiedLinkError("simulated: libNativeVideoPlayer cannot load") }
            nativeBackendAvailable = { probeNativeBackend() }
            val backends = Collections.synchronizedList(mutableListOf<DesktopVideoBackend>())
            scene({
                DesktopVideoPlayer(
                    videoPath = File(fixtures, "h264.mp4").absolutePath,
                    modifier = Modifier.fillMaxSize(),
                    onBackendChosen = { backends += it },
                )
            }) { scene ->
                awaitTrue(scene, 5_000) { backends.isNotEmpty() }
                Thread.sleep(500)
                assertEquals(listOf(DesktopVideoBackend.VLC), backends.toList())
            }
            assertTrue(uncaught.isEmpty(), "uncaught: $uncaught")
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun unsupportedInputFallsBackToVlc() {
        val backends = Collections.synchronizedList(mutableListOf<DesktopVideoBackend>())
        scene({
            DesktopVideoPlayer(
                videoPath = "/nonexistent/clip.mp4",
                modifier = Modifier.fillMaxSize(),
                onBackendChosen = { backends += it },
            )
        }) { scene ->
            awaitTrue(scene, 5_000) { DesktopVideoBackend.VLC in backends }
            assertEquals(listOf(DesktopVideoBackend.NATIVE, DesktopVideoBackend.VLC), backends.toList())
        }
    }

    @Test
    fun slowSegmentBeyondWatchdogStaysOnNative() {
        val port = startHlsServer(File(fixtures, "hls"), segmentDelayMs = 3_000)
        val firstFrame = AtomicBoolean(false)
        val unplayable = AtomicBoolean(false)
        scene({
            NativeAvPlayer(
                videoPath = "http://localhost:$port/index.m3u8",
                aspectRatio = null,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                muted = true,
                onFirstFrameRendered = { firstFrame.set(true) },
                onUnplayable = { unplayable.set(true) },
                watchdogMs = 1_000,
            )
        }) { scene ->
            awaitTrue(scene, 20_000) { firstFrame.get() || unplayable.get() }
            assertFalse(unplayable.get(), "slow segment must not trigger the VLC fallback")
            assertTrue(firstFrame.get(), "first frame never arrived")
        }
    }

    @Test
    fun slowMotionOutlastsASeekThatWaitsForItsSegment() {
        val port = startHlsServer(File(fixtures, "hls"), segmentDelayMs = 1_500)
        val playback = VideoPlayback()
        val firstFrame = AtomicBoolean(false)
        scene({
            NativeAvPlayer(
                videoPath = "http://localhost:$port/index.m3u8",
                aspectRatio = null,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                muted = true,
                onFirstFrameRendered = { firstFrame.set(true) },
                onUnplayable = {},
                playback = playback,
            )
        }) { scene ->
            awaitTrue(scene, 20_000) { firstFrame.get() && playback.takesSpeed && playback.durationMs > 0 }
            playback.toggleSlowMotion()
            playback.seekTo(2_100)
            awaitTrue(scene, 20_000) { playback.positionMs in 2_150..2_400 }
            fun run(ms: Long) = System.currentTimeMillis().let { from -> awaitTrue(scene, ms + 1_000) { System.currentTimeMillis() - from >= ms } }
            run(600)
            val from = playback.positionMs
            run(1_000)
            val moved = playback.positionMs - from
            assertTrue(moved in 350..650, "moved $moved ms in a second")
        }
    }

    @Test
    fun segmentsShorterThanTheirByteRangesFallBackFromAStuckNativePlayer() {
        val (playlist, pieces) = paddedFixture(File(fixtures, "hls"))
        val stored = HlsSegments(playlist).all
        val body = playlist.encodeToByteArray()
        // The server before the fix: each piece answered short of the range the playlist promised.
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                if (exchange.requestURI.path.endsWith(".m3u8")) {
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                    return@createContext
                }
                val start = exchange.requestHeaders.getFirst("Range").removePrefix("bytes=").substringBefore('-').toLong()
                val piece = pieces[stored.indexOfFirst { it.offset == start }]
                exchange.responseHeaders.add("Content-Range", "bytes $start-${start + piece.size - 1}/${stored.last().end}")
                exchange.sendResponseHeaders(206, piece.size.toLong())
                exchange.responseBody.use { it.write(piece) }
            }
            start()
        }
        server = s
        val unplayable = AtomicBoolean(false)
        val first = AtomicBoolean(false)
        scene({
            NativeAvPlayer(
                videoPath = "http://localhost:${s.address.port}/index.m3u8",
                aspectRatio = null,
                modifier = Modifier.fillMaxSize(),
                muted = true,
                onFirstFrameRendered = { first.set(true) },
                onUnplayable = { unplayable.set(true) },
                watchdogMs = 2_000,
            )
        }) { scene ->
            awaitTrue(scene, 15_000) { unplayable.get() }
            assertFalse(first.get(), "a player stuck at 0 must not report a first frame")
        }
    }

    private fun playsThroughChooser(uri: String) {
        val firstFrame = AtomicBoolean(false)
        val backends = Collections.synchronizedList(mutableListOf<DesktopVideoBackend>())
        scene({
            DesktopVideoPlayer(
                videoPath = uri,
                modifier = Modifier.fillMaxSize(),
                showControls = false,
                muted = true,
                onFirstFrameRendered = { firstFrame.set(true) },
                onBackendChosen = { backends += it },
            )
        }) { scene ->
            awaitTrue(scene, 10_000) { firstFrame.get() }
            assertEquals(listOf(DesktopVideoBackend.NATIVE), backends.toList(), "native backend must render the fixture without falling back to VLC")
            awaitTrue(scene, 2_000) { centreSeg(scene) != Seg.BLANK }
            val seg = centreSeg(scene)
            assertTrue(seg == Seg.RED || seg == Seg.LIME, "first frame should be the red/lime opening, was $seg")
            assertTrue(nonBlankFraction(scene) > 0.9, "rendered frame mostly blank")
        }
    }

    private fun scene(content: @Composable () -> Unit, block: (ImageComposeScene) -> Unit) {
        val scene = ImageComposeScene(320, 240) { content() }
        try {
            block(scene)
        } finally {
            scene.close()
        }
    }

    private fun render(scene: ImageComposeScene) = run {
        Snapshot.sendApplyNotifications()
        scene.render(System.nanoTime()).toComposeImageBitmap().toPixelMap()
    }

    private fun classify(c: Color): Seg {
        val r = c.red; val g = c.green; val b = c.blue
        return when {
            c.alpha < 0.5f || (r < 0.1f && g < 0.1f && b < 0.1f) -> Seg.BLANK
            r > 0.75f && g > 0.75f && b < 0.3f -> Seg.YELLOW
            r > 0.75f && g < 0.3f && b < 0.3f -> Seg.RED
            g > 0.75f && r < 0.3f && b < 0.3f -> Seg.LIME
            b > 0.75f && r < 0.3f && g < 0.3f -> Seg.BLUE
            else -> Seg.OTHER
        }
    }

    private fun centreSeg(scene: ImageComposeScene): Seg = render(scene).let { classify(it[it.width / 2, it.height / 2]) }

    private fun nonBlankFraction(scene: ImageComposeScene): Double {
        val px = render(scene)
        var total = 0; var nonBlank = 0
        for (x in px.width / 4 until px.width * 3 / 4 step 4) for (y in px.height / 4 until px.height * 3 / 4 step 4) {
            total++
            if (classify(px[x, y]) != Seg.BLANK) nonBlank++
        }
        return nonBlank.toDouble() / total
    }

    private fun awaitTrue(scene: ImageComposeScene, timeoutMs: Long, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            render(scene)
            if (cond()) return
            Thread.sleep(16)
        }
        error("condition not met within $timeoutMs ms")
    }

    // Each stored range a whole block longer than the piece served, as the encrypted payload's padding leaves it.
    private fun paddedFixture(dir: File): Pair<String, List<ByteArray>> {
        val (fixture, pieces) = fixture(dir)
        var offset = 0L
        val padded = Regex("""#EXT-X-BYTERANGE:(\d+)@\d+""").replace(fixture) {
            val stored = (it.groupValues[1].toLong() / 16 + 1) * 16
            "#EXT-X-BYTERANGE:$stored@$offset".also { offset += stored }
        }
        return padded to pieces
    }

    private fun fixture(dir: File): Pair<String, List<ByteArray>> {
        val stream = File(dir, "stream.ts").readBytes()
        val playlist = File(dir, "index.m3u8").readText()
        return playlist to HlsSegments(playlist).all.map { stream.copyOfRange(it.offset.toInt(), it.end.toInt()) }
    }

    private fun startHlsServer(dir: File, segmentDelayMs: Long = 0, padded: Boolean = false): Int {
        val (playlist, pieces) = if (padded) paddedFixture(dir) else fixture(dir)
        val segments = HlsSegments(playlist)
        val s = startLocalHlsServer(segments) { segment ->
            segmentRequests += "${segment.offset}+${segment.length}"
            Thread.sleep(segmentDelayMs)
            pieces[segments.all.indexOf(segment)]
        }
        server = s
        return s.address.port
    }
}
