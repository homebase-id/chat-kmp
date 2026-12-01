package id.homebase.api.video.hls

/**
 * The segments of a single-file HLS playlist, by the byte range each `#EXT-X-BYTERANGE` gives it in the stored payload
 * (a range without an offset follows the one before). Each segment was encrypted on its own, so only a whole one
 * decrypts.
 */
class HlsSegments(playlist: String) {
    val ranges: List<LongRange> = buildList {
        var next = 0L
        for (line in playlist.lineSequence().map(String::trim).filter { it.startsWith(BYTERANGE) }) {
            val spec = line.removePrefix(BYTERANGE)
            val length = spec.substringBefore('@').toLong()
            val offset = spec.substringAfter('@', "").toLongOrNull() ?: next
            add(offset until offset + length)
            next = offset + length
        }
    }

    /**
     * What a player asked for at [start] in the playlist's offsets, at most [length] bytes: the segment holding [start],
     * decrypted whole by [segment] and cut from [start]'s place in it. Players ask for one whole segment; a request
     * resumed inside one still lands right, and one running past it gets that segment's end only, since a decrypted
     * segment is shorter than its range and the next one's bytes can't sit at the offsets asked for. Empty past the
     * end or in a segment's padding; null when the segment isn't there.
     */
    suspend fun read(start: Long, length: Long?, segment: suspend (LongRange) -> ByteArray?): ByteArray? {
        val range = ranges.firstOrNull { start in it } ?: return ByteArray(0)
        val plain = segment(range) ?: return null
        val from = (start - range.first).coerceAtMost(plain.size.toLong()).toInt()
        val to = length?.let { (from + it).coerceAtMost(plain.size.toLong()).toInt() } ?: plain.size
        return if (from == 0 && to == plain.size) plain else plain.copyOfRange(from, to)
    }

    private companion object {
        const val BYTERANGE = "#EXT-X-BYTERANGE:"
    }
}
