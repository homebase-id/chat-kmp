package id.homebase.api.video

import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.hls.readSps

/**
 * Whether [movie], at [videoBitrateBps] ([Mp4Movie.videoTrackBitrateBps]), can be sent as it is (THUMBNAILS.md, "Video"):
 * the right format, no larger than [quality]'s frame, and at most its bitrate, whatever the frame's size.
 */
internal fun meetsWithoutTranscode(movie: Mp4Movie, videoBitrateBps: Int?, quality: VideoQuality): Boolean {
    if (movie.trimmedByEdits || movie.video.nalLengthSize != 4) return false
    val sps = movie.video.sps.firstOrNull()?.let(::readSps) ?: return false
    if (sps.bitDepthLuma != 8 || sps.bitDepthChroma != 8 || sps.chromaFormat != 1) return false
    if (movie.mayBeHdr) return false
    val audio = movie.audio
    if (audio != null && (audio.profile != AAC_LC_PROFILE || audio.channels !in 1..2)) return false
    val targets = quality.targets()
    if (minOf(sps.width, sps.height) > targets.shortEdgePx) return false
    return videoBitrateBps != null && videoBitrateBps <= targets.videoBitrateBps
}

// ADTS's profile field: the audio object type less one.
private const val AAC_LC_PROFILE = 1
