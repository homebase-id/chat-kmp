package id.homebase.api.video

/**
 * The HDR rule: a PQ or HLG transfer, or BT.2020 primaries, as the video's own tags number them ([VideoColour]).
 * Send-as-is and the sent file's hdr flag read them.
 */

/** ISO/IEC 23091-2 code points, as the SPS and the MP4 colr box carry them. */
internal class VideoColour(val primaries: Int, val transfer: Int) {
    val isHdr: Boolean get() = transfer == PQ || transfer == HLG || primaries == BT2020

    private companion object {
        const val BT2020 = 9
        const val PQ = 16
        const val HLG = 18
    }
}

/**
 * Luma bit depth inferred from an ffprobe `pix_fmt` token, or null when the token is blank/absent
 * (undeterminable). ffmpeg names 10/12-bit formats with a `10`/`12` infix (e.g. `yuv420p10le`,
 * `p010le`); a present token without one is a positive 8-bit result.
 */
internal fun bitDepthFromPixFmt(pixFmt: String?): Int? {
    val f = pixFmt?.trim()?.lowercase()
    return when {
        f.isNullOrBlank() -> null
        "12" in f -> 12
        "10" in f || f.startsWith("p010") -> 10
        else -> 8
    }
}
