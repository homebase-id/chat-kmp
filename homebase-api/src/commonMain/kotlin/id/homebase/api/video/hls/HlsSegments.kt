package id.homebase.api.video.hls

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.video.VideoPrefetchDriveAccess
import kotlinx.coroutines.CancellationException
import kotlin.uuid.Uuid

/**
 * The segments of a single-file HLS playlist, by the byte range each `#EXT-X-BYTERANGE` gives it in the stored payload
 * (a range without an offset follows the one before). Each segment was encrypted on its own, so only a whole one
 * decrypts, under the IV the playlist names for it as a player reads it: `#EXT-X-KEY`'s IV, or the segment's media
 * sequence number without one.
 */
class HlsSegments(playlist: String) {
    class Segment(val offset: Long, val length: Long, val iv: ByteArray) {
        val end: Long get() = offset + length
    }

    val all: List<Segment> = buildList {
        val lines = playlist.lineSequence().map(String::trim).toList()
        val keyIv = lines.firstOrNull { it.startsWith(KEY) }?.let { IV.find(it)?.groupValues?.get(1)?.hexToByteArray() }
        var sequence = lines.firstOrNull { it.startsWith(MEDIA_SEQUENCE) }?.removePrefix(MEDIA_SEQUENCE)?.toLongOrNull() ?: 0L
        var next = 0L
        for (line in lines.filter { it.startsWith(BYTERANGE) }) {
            val spec = line.removePrefix(BYTERANGE).trim()
            val length = spec.substringBefore('@').trim().toLongOrNull()
            if (length == null) {
                Logger.w(tag = TAG) { "skipping a malformed byte range: $line" }
                continue
            }
            val offset = spec.substringAfter('@', "").trim().toLongOrNull() ?: next
            add(Segment(offset, length, keyIv ?: sequenceIv(sequence)))
            next = offset + length
            sequence++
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
        const val TAG = "VideoHLS"
        const val BYTERANGE = "#EXT-X-BYTERANGE:"
        const val KEY = "#EXT-X-KEY:"
        const val MEDIA_SEQUENCE = "#EXT-X-MEDIA-SEQUENCE:"
        val IV = Regex("""IV=0[xX]([0-9a-fA-F]{32})""")

        // RFC 8216 5.2: the sequence number as a 128-bit big-endian integer.
        fun sequenceIv(sequence: Long) = ByteArray(16) { i -> if (i < 8) 0 else (sequence shr (8 * (15 - i))).toByte() }
    }
}

/**
 * The bytes a player asked for at [start] (and [length]) of an HLS video, each segment read through
 * [VideoPrefetchDriveAccess.getSegmentDecrypted] under the IV the playlist gives it. A failed read is logged and null.
 */
suspend fun VideoPrefetchDriveAccess.readHls(
    segments: HlsSegments,
    driveId: Uuid,
    fileId: Uuid,
    key: String,
    keyHeader: KeyHeader,
    start: Long,
    length: Long?,
): ByteArray? = try {
    segments.read(start, length) { getSegmentDecrypted(driveId, fileId, key, KeyHeader(it.iv, keyHeader.aesKey), it.offset, it.length) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.e(tag = "VideoHLS", throwable = e) { "segment read failed: fileId=$fileId key=$key start=$start length=$length" }
    null
}
