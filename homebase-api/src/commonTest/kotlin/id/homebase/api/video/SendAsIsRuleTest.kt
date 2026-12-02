package id.homebase.api.video

import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.hls.Mp4Sample
import id.homebase.api.video.hls.Mp4Track
import id.homebase.api.video.hls.readSps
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
    private val untagged = "6764000aacd94426c044000003000400000300083c489658".hexToByteArray()
    private val bt709 = "6764000aacd94426c05a808080a000000300200000030041e244b2c0".hexToByteArray()
    private val pq = "6764000aacd94426c05a848804a000000300200000030041e244b2c0".hexToByteArray()
    private val hlg = "6764000aacd94426c05a848904a000000300200000030041e244b2c0".hexToByteArray()
    private val fullHd = "67640028acd940780227e5c044000003000400000300083c60c658".hexToByteArray()

    private fun Mp4Movie.withSps(sps: ByteArray, colr: VideoColour? = null) =
        with(video = Mp4Track.Avc(video.nalLengthSize, listOf(sps), video.pps, colr))

    @Test
    fun hdrIsReadFromTheVideosOwnTagsAndUntaggedIsSdr() {
        assertTrue(meetsWithoutTranscode(movie().withSps(untagged), VideoQuality.STANDARD), "untagged")
        assertTrue(meetsWithoutTranscode(movie().withSps(bt709), VideoQuality.STANDARD), "BT.709")
        assertFalse(meetsWithoutTranscode(movie().withSps(pq), VideoQuality.STANDARD), "PQ in the SPS")
        assertFalse(meetsWithoutTranscode(movie().withSps(hlg), VideoQuality.STANDARD), "HLG in the SPS")
        assertFalse(meetsWithoutTranscode(movie().withSps(untagged, colr = VideoColour(primaries = 9, transfer = 1)), VideoQuality.STANDARD), "BT.2020 in colr")
        assertFalse(meetsWithoutTranscode(movie().withSps(bt709, colr = VideoColour(primaries = 9, transfer = 16)), VideoQuality.STANDARD), "PQ in colr")
    }

    // The fixture's moov with [boxes] added to the end of its avc1 sample entry, every parent's size grown to match.
    private fun moovWithSampleEntryBoxes(vararg boxes: ByteArray): ByteArray {
        val moov = moov()
        val extra = boxes.fold(ByteArray(0), ByteArray::plus)
        fun Mp4Box.child(type: String, skip: Int = 0) = mp4Boxes(moov, start + skip, end).firstOrNull { it.type == type }
        val parents = mp4Boxes(moov, 0, moov.size).filter { it.type == "trak" }.firstNotNullOf { trak ->
            val mdia = trak.child("mdia") ?: return@firstNotNullOf null
            val minf = mdia.child("minf") ?: return@firstNotNullOf null
            val stbl = minf.child("stbl") ?: return@firstNotNullOf null
            val stsd = stbl.child("stsd") ?: return@firstNotNullOf null
            // stsd's entry count, and avc1's 78 bytes of fields, come before their children.
            val avc1 = stsd.child("avc1", skip = 8) ?: return@firstNotNullOf null
            listOf(trak, mdia, minf, stbl, stsd, avc1)
        }
        val at = parents.last().end
        val out = moov.copyOfRange(0, at) + extra + moov.copyOfRange(at, moov.size)
        for (box in parents) {
            val header = box.start - 8
            val size = (0..3).fold(0) { acc, k -> (acc shl 8) or (out[header + k].toInt() and 0xFF) } + extra.size
            for (k in 0..3) out[header + k] = (size ushr (24 - 8 * k)).toByte()
        }
        return out
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) +
            type.encodeToByteArray() + payload
    }

    private fun nclx(primaries: Int, transfer: Int) =
        box("colr", "nclx".encodeToByteArray() + byteArrayOf(0, primaries.toByte(), 0, transfer.toByte(), 0, 9, 0))

    @Test
    fun theColrBoxIsReadFromTheFileEvenAfterAnIccProfile() {
        fun parsed(vararg boxes: ByteArray) = assertNotNull(Mp4Movie.parse(moovWithSampleEntryBoxes(*boxes)))
        val icc = box("colr", "prof".encodeToByteArray() + ByteArray(16))
        assertTrue(meetsWithoutTranscode(parsed(nclx(primaries = 1, transfer = 1)), VideoQuality.STANDARD), "BT.709")
        assertFalse(meetsWithoutTranscode(parsed(nclx(primaries = 9, transfer = 16)), VideoQuality.STANDARD), "PQ")
        assertFalse(meetsWithoutTranscode(parsed(icc, nclx(primaries = 9, transfer = 18)), VideoQuality.STANDARD), "HLG after an ICC profile")
        assertFalse(meetsWithoutTranscode(parsed(box("mdcv", ByteArray(24))), VideoQuality.STANDARD), "mastering metadata")
    }

    @Test
    fun aVuiCutShortIsNotTakenForUntagged() {
        val cut = (1 until bt709.size).map { bt709.copyOf(it) }.first { readSps(it)?.colourReadable == false }
        assertFalse(meetsWithoutTranscode(movie().withSps(cut), VideoQuality.STANDARD))
    }

    // Sample bytes over the media duration, whatever the codec: the same number the as-is check works out.
    @Test
    fun theSourceBitrateIsReadFromTheMoov() {
        val fromTrack = assertNotNull(Mp4Movie.videoTrackBitrateBps(moov()))
        val fromMovie = assertNotNull(movie().videoBitrateBps)
        assertTrue(kotlin.math.abs(fromTrack - fromMovie) / fromMovie < 0.05, "$fromTrack against $fromMovie")
    }

    @Test
    fun aFrameLargerThanTheSettingIsTranscoded() {
        assertFalse(meetsWithoutTranscode(movie().withSps(fullHd), VideoQuality.STANDARD))
    }

    private fun Mp4Movie.atVideoBitrate(bps: Int): Mp4Movie {
        val scale = bps / assertNotNull(videoBitrateBps)
        return with(samples = samples.map {
            if (it.track is Mp4Track.Avc) Mp4Sample(it.track, it.offset, (it.size * scale).toInt(), it.dts90k, it.pts90k, it.isKey) else it
        })
    }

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
