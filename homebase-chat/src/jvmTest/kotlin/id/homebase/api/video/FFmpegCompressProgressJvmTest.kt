package id.homebase.api.video

import id.homebase.chat.TestTempDirs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue

class FFmpegCompressProgressJvmTest {

    // Long and large enough to take several of ffmpeg's half-second progress reports.
    @Test
    fun compressProgressMovesThroughTheVideoInsteadOfJumpingToTheEnd() = runTest(timeout = 5.minutes) {
        assumeTrue("FFmpeg binaries not bundled in this test classpath", FFmpegBinaryManager.isAvailable())
        val dir = TestTempDirs.dir("compress-progress").toFile()
        try {
            val source = File(dir, "source.mp4").absolutePath
            VideoTestHelper.exec(
                FFmpegBinaryManager.ffmpegPath(), "-y", "-f", "lavfi", "-i", "testsrc2=duration=20:size=1920x1080:rate=30",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", source,
            )

            val seen = mutableListOf<Float>()
            FFmpegUtils.compressVideo(source, onProgress = { seen += it }, trimStartMs = null, trimEndMs = null, quality = VideoQuality.STANDARD, keepMetadata = false)
                .let { File(it).delete() }

            assertTrue(seen.isNotEmpty(), "no progress reported")
            assertTrue(seen.first() < 1f, "the first report already said done: $seen")
            assertTrue(seen.any { it > 0f && it < 1f }, "progress never passed through the middle: $seen")
        } finally {
            dir.deleteRecursively()
        }
    }
}
