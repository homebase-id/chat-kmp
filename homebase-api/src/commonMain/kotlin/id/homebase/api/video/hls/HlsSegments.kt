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
     * What a player asked for: [length] bytes, or everything to the end, from [start] in the playlist's offsets. Players
     * ask for one whole segment; a request resumed inside one, or running over several, still gets every segment it
     * touches decrypted whole by [segment] and is cut from [start]'s place in the first. Null when a segment isn't there.
     */
    suspend fun read(start: Long, length: Long?, segment: suspend (LongRange) -> ByteArray?): ByteArray? {
        val end = length?.let { start + it } ?: Long.MAX_VALUE
        val touched = ranges.filter { it.last >= start && it.first < end }
        if (touched.isEmpty()) return ByteArray(0)
        val parts = touched.map { segment(it) ?: return null }
        val plain = parts.singleOrNull() ?: parts.reduce(ByteArray::plus)
        val from = (start - touched.first().first).coerceIn(0L, plain.size.toLong()).toInt()
        val to = length?.let { (from + it).coerceAtMost(plain.size.toLong()).toInt() } ?: plain.size
        return if (from == 0 && to == plain.size) plain else plain.copyOfRange(from, to)
    }

    private companion object {
        const val BYTERANGE = "#EXT-X-BYTERANGE:"
    }
}
