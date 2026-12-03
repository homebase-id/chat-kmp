package id.homebase.api.video

/** ISO/IEC 23091-2 code points, as the SPS and the MP4 colr box carry them. */
internal class VideoColour(val primaries: Int, val transfer: Int) {
    val isHdr: Boolean get() = transfer == PQ || transfer == HLG || primaries == BT2020

    private companion object {
        const val BT2020 = 9
        const val PQ = 16
        const val HLG = 18
    }
}
