package id.homebase.api.video

import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.hls.Mp4Track
import id.homebase.api.video.hls.readSps

/** Whether [movie] already is what [quality]'s transcode would make, so it can be sent as it is (THUMBNAILS.md, "Video"). */
internal fun meetsWithoutTranscode(movie: Mp4Movie, quality: VideoQuality): Boolean {
    if (movie.trimmedByEdits || movie.video.nalLengthSize != 4) return false
    val sps = movie.video.sps.firstOrNull()?.let(::readSps) ?: return false
    if (sps.bitDepthLuma != 8 || sps.bitDepthChroma != 8 || sps.chromaFormat != 1) return false
    if (sps.colour?.isHdr == true || movie.video.colr?.isHdr == true) return false
    val audio = movie.audio
    if (audio != null && (audio.profile != AAC_LC_PROFILE || audio.channels !in 1..2)) return false
    val targets = quality.targets()
    if (minOf(sps.width, sps.height) > targets.shortEdgePx) return false
    val seconds = (movie.end90k - movie.start90k) / 90_000.0
    if (seconds <= 0) return false
    val videoBits = movie.samples.filter { it.track is Mp4Track.Avc }.sumOf { it.size.toLong() } * 8
    return videoBits / seconds <= targets.videoBitrateBps
}

// ADTS's profile field: the audio object type less one.
private const val AAC_LC_PROFILE = 1
