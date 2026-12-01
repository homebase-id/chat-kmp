package id.homebase.api.video

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue

/** The desktop's compress progress, read from the bundled ffmpeg's own -progress output. */
class FFmpegCompressProgressJvmTest {

    // Long and large enough to take several of ffmpeg's half-second progress reports.
    @Test
    fun compressProgressMovesThroughTheVideoInsteadOfJumpingToTheEnd() = runTest {
        assumeTrue("FFmpeg binaries not bundled in this test classpath", FFmpegBinaryManager.isAvailable())
        val source = File.createTempFile("progress_", ".mp4").apply { deleteOnExit() }
        val made = ProcessBuilder(
            FFmpegBinaryManager.ffmpegPath(), "-y", "-f", "lavfi", "-i", "testsrc2=duration=20:size=1280x720:rate=30",
            "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", source.absolutePath,
        ).redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() }
        assertTrue(made == 0, "making the source clip failed")

        val seen = mutableListOf<Float>()
        val out = FFmpegUtils.compressVideo(source.absolutePath, onProgress = { seen += it }, trimStartMs = null, trimEndMs = null, quality = VideoQuality.STANDARD, keepMetadata = false)
        File(out).delete()

        assertTrue(seen.isNotEmpty(), "no progress reported")
        assertTrue(seen.first() < 1f, "the first report already said done: $seen")
        assertTrue(seen.any { it > 0f && it < 1f }, "progress never passed through the middle: $seen")
    }
}
