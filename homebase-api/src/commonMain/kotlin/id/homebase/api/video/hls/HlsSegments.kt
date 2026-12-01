package id.homebase.api.video.hls

/**
 * The segments of a single-file HLS playlist, by the byte range each `#EXT-X-BYTERANGE` gives it in the stored payload
 * (a range without an offset follows the one before). Each segment was encrypted on its own, so only a whole one
 * decrypts.
 */
class HlsSegments(playlist: String) {
    data class Segment(val offset: Long, val length: Long) {
        val end: Long get() = offset + length
    }

    val all: List<Segment> = buildList {
        var next = 0L
        for (line in playlist.lineSequence().map(String::trim).filter { it.startsWith(BYTERANGE) }) {
            val spec = line.removePrefix(BYTERANGE)
            val segment = Segment(offset = spec.substringAfter('@', "").toLongOrNull() ?: next, length = spec.substringBefore('@').toLong())
            add(segment)
            next = segment.end
        }
    }

    /**
     * What a player asked for at [start] in the playlist's offsets, at most [length] bytes: the segment holding [start],
     * decrypted whole by [read] and cut from [start]'s place in it. Players ask for one whole segment; a request
     * resumed inside one still lands right, and one running past it gets that segment's end only, since a decrypted
     * segment is shorter than its range and the next one's bytes can't sit at the offsets asked for. Empty past the
     * last segment or in a segment's padding; null when no segment holds [start] before that, or [read] finds none.
     */
    suspend fun read(start: Long, length: Long?, read: suspend (Segment) -> ByteArray?): ByteArray? {
        val segment = all.firstOrNull { start >= it.offset && start < it.end }
            ?: return if (all.isNotEmpty() && start >= all.last().end) ByteArray(0) else null
        val plain = read(segment) ?: return null
        val from = (start - segment.offset).coerceAtMost(plain.size.toLong()).toInt()
        val to = length?.let { (from + it).coerceAtMost(plain.size.toLong()).toInt() } ?: plain.size
        return if (from == 0 && to == plain.size) plain else plain.copyOfRange(from, to)
    }

    private companion object {
        const val BYTERANGE = "#EXT-X-BYTERANGE:"
    }
}
