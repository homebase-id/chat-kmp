package id.homebase.api.file

import id.homebase.api.util.pickedFileUrl
import id.homebase.api.util.toJsBlob
import id.homebase.api.video.SampleVideoFixture
import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.readMoov
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

// A picked file on web is a File behind a blob: URL; the common moov reader reads it in slices, as a file elsewhere.
class PickedFileRangesTest {
    @Test
    fun aBlobUrlIsReadInRangesLikeAFile() = runTest {
        val bytes = SampleVideoFixture.bytes
        val url = pickedFileUrl(bytes.toJsBlob("video/mp4"))
        val ranges = WebFileOperationsProvider().openRanges(url)
        assertEquals(bytes.size.toLong(), ranges.size())
        assertContentEquals(bytes.copyOfRange(100, 400), ranges.read(100, 300))
        assertContentEquals(bytes.copyOfRange(7, 19), WebFileOperationsProvider().readFileRange(url, 7, 12))
    }

    @Test
    fun theSourceBitrateComesFromTheSameReaderOnWeb() = runTest {
        val url = pickedFileUrl(SampleVideoFixture.bytes.toJsBlob("video/mp4"))
        val fromBlob = readMoov(WebFileOperationsProvider(), url)
        val fs = FakeFileSystem().apply { write("/v.mp4".toPath()) { write(SampleVideoFixture.bytes) } }
        val fromFile = readMoov(OkioFileOperationsProvider(fs, "/tmp"), "/v.mp4")
        assertContentEquals(fromFile, fromBlob)
        assertEquals(Mp4Movie.videoTrackBitrateBps(fromFile!!), Mp4Movie.videoTrackBitrateBps(fromBlob!!))
    }
}
