package id.homebase.api.video

import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.hls.Mp4Sample
import id.homebase.api.video.hls.Mp4Track
import id.homebase.api.video.hls.VideoColour
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * When a video goes out without a transcode (THUMBNAILS.md, "Video"), on every platform. The fixture is 6 s of 320x180
 * 8-bit H.264 with stereo AAC-LC at a low bitrate, so it meets both settings; each case changes one thing that must
 * force a transcode.
 */
class SendAsIsRuleTest {
    private fun moov(bytes: ByteArray = SampleVideoFixture.bytes): ByteArray {
        val box = mp4Boxes(bytes, 0, bytes.size).single { it.type == "moov" }
        return bytes.copyOfRange(box.start, box.end)
    }

    private fun movie(bytes: ByteArray = SampleVideoFixture.bytes) = assertNotNull(Mp4Movie.parse(moov(bytes)))

    private fun Mp4Movie.with(video: Mp4Track.Avc = this.video, audio: Mp4Track.Aac? = this.audio, samples: List<Mp4Sample> = this.samples) =
        Mp4Movie(video, audio, samples, start90k, end90k, trimmedByEdits)

    @Test
    fun aSmallSdrH264WithAacLcMeetsBothSettings() {
        for (quality in listOf(VideoQuality.STANDARD, VideoQuality.HIGH)) assertTrue(meetsWithoutTranscode(movie(), quality), "$quality")
    }

    // SPSs libx264 wrote for these tags (ffmpeg -color_primaries/-color_trc), so the VUI is read as encoders write it.
    private fun sps(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val untagged = sps("6764000aacd94426c044000003000400000300083c489658")
    private val bt709 = sps("6764000aacd94426c05a808080a000000300200000030041e244b2c0")
    private val pq = sps("6764000aacd94426c05a848804a000000300200000030041e244b2c0")
    private val hlg = sps("6764000aacd94426c05a848904a000000300200000030041e244b2c0")
    private val fullHd = sps("67640028acd940780227e5c044000003000400000300083c60c658")

    private fun Mp4Movie.withSps(sps: ByteArray, colr: VideoColour? = null) =
        with(video = Mp4Track.Avc(video.nalLengthSize, listOf(sps), video.pps, colr))

    // An untagged video plays as SDR everywhere, so it isn't HDR; the video's own tags decide, not a platform probe.
    @Test
    fun hdrIsReadFromTheVideosOwnTagsAndUntaggedIsSdr() {
        assertTrue(meetsWithoutTranscode(movie().withSps(untagged), VideoQuality.STANDARD), "untagged")
        assertTrue(meetsWithoutTranscode(movie().withSps(bt709), VideoQuality.STANDARD), "BT.709")
        assertFalse(meetsWithoutTranscode(movie().withSps(pq), VideoQuality.STANDARD), "PQ in the SPS")
        assertFalse(meetsWithoutTranscode(movie().withSps(hlg), VideoQuality.STANDARD), "HLG in the SPS")
        assertFalse(meetsWithoutTranscode(movie().withSps(untagged, colr = VideoColour(primaries = 9, transfer = 1)), VideoQuality.STANDARD), "BT.2020 in colr")
        assertFalse(meetsWithoutTranscode(movie().withSps(bt709, colr = VideoColour(primaries = 9, transfer = 16)), VideoQuality.STANDARD), "PQ in colr")
    }

    @Test
    fun aFrameLargerThanTheSettingIsTranscoded() {
        assertFalse(meetsWithoutTranscode(movie().withSps(fullHd), VideoQuality.STANDARD))
    }

    private fun Mp4Movie.atVideoBitrate(bps: Int): Mp4Movie {
        val seconds = (end90k - start90k) / 90_000.0
        val videoBytes = samples.filter { it.track is Mp4Track.Avc }.sumOf { it.size.toLong() }
        val scale = bps * seconds / 8 / videoBytes
        return with(samples = samples.map {
            if (it.track is Mp4Track.Avc) Mp4Sample(it.track, it.offset, (it.size * scale).toInt(), it.dts90k, it.pts90k, it.isKey) else it
        })
    }

    // A small frame isn't held to an area-scaled share: under the setting's own bitrate is small enough.
    @Test
    fun aSmallFrameUnderTheSettingsBitrateIsSentAsItIs() {
        for (quality in listOf(VideoQuality.STANDARD, VideoQuality.HIGH)) {
            assertTrue(meetsWithoutTranscode(movie().atVideoBitrate(700_000), quality), "$quality")
        }
    }

    @Test
    fun aBitrateOverTheSettingsIsTranscoded() {
        assertFalse(meetsWithoutTranscode(movie().atVideoBitrate(2_600_000), VideoQuality.STANDARD))
        assertTrue(meetsWithoutTranscode(movie().atVideoBitrate(2_600_000), VideoQuality.HIGH))
        assertFalse(meetsWithoutTranscode(movie().atVideoBitrate(5_100_000), VideoQuality.HIGH))
    }

    @Test
    fun audioOtherThanStereoAacLcIsTranscoded() {
        val movie = movie()
        val aac = assertNotNull(movie.audio)
        assertFalse(meetsWithoutTranscode(movie.with(audio = Mp4Track.Aac(0, aac.sampleRateIndex, 2)), VideoQuality.STANDARD), "AAC Main")
        assertFalse(meetsWithoutTranscode(movie.with(audio = Mp4Track.Aac(1, aac.sampleRateIndex, 6)), VideoQuality.STANDARD), "5.1")
        assertTrue(meetsWithoutTranscode(movie.with(audio = null), VideoQuality.STANDARD), "no audio")
    }

    @Test
    fun nalLengthsOtherThanFourBytesAreTranscoded() {
        val movie = movie()
        assertFalse(meetsWithoutTranscode(movie.with(video = Mp4Track.Avc(2, movie.video.sps, movie.video.pps)), VideoQuality.STANDARD))
    }

    @Test
    fun aFileTrimmedByItsEditListIsTranscoded() {
        // The fixture's edits show all 6 s; halve the first one's duration, as an editor's trim does.
        val bytes = SampleVideoFixture.bytes.copyOf()
        val elst = bytes.indexOfSequence("elst".encodeToByteArray())
        val durationAt = elst + 12
        val duration = ((bytes[durationAt].toInt() and 0xFF) shl 24) or ((bytes[durationAt + 1].toInt() and 0xFF) shl 16) or
            ((bytes[durationAt + 2].toInt() and 0xFF) shl 8) or (bytes[durationAt + 3].toInt() and 0xFF)
        val half = duration / 2
        for (i in 0..3) bytes[durationAt + i] = (half ushr (24 - 8 * i)).toByte()
        val trimmed = movie(bytes)
        assertTrue(trimmed.trimmedByEdits)
        assertFalse(meetsWithoutTranscode(trimmed, VideoQuality.STANDARD))
        assertFalse(movie().trimmedByEdits, "an edit that only skips the encoder's start delay isn't a trim")
    }

    private fun ByteArray.indexOfSequence(needle: ByteArray): Int =
        (0..size - needle.size).first { i -> needle.indices.all { this[i + it] == needle[it] } }
}
