package id.homebase.api.video.hls

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.video.VideoPrefetchDriveAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
        var sequence = lines.firstOrNull { it.startsWith(MEDIA_SEQUENCE) }?.removePrefix(MEDIA_SEQUENCE)?.toLongOrNull() ?: 0L
        var keyIv: ByteArray? = null
        var next = 0L
        for (line in lines) {
            if (line.startsWith(KEY)) keyIv = IV.find(line)?.groupValues?.get(1)?.padStart(32, '0')?.hexToByteArray()
            if (!line.startsWith(BYTERANGE)) continue
            val spec = line.removePrefix(BYTERANGE).trim()
            val length = spec.substringBefore('@').trim().toLongOrNull()
            val offset = if ('@' in spec) spec.substringAfter('@').trim().toLongOrNull() else next
            if (length == null || length <= 0 || offset == null || offset < 0) {
                Logger.w(tag = TAG) { "skipping a malformed byte range: $line" }
            } else {
                add(Segment(offset, length, keyIv ?: sequenceIv(sequence)))
                next = offset + length
            }
            sequence++
        }
    }

    /** The segments lie in the payload in order and don't overlap, so it can be decrypted as it streams in. */
    val inOrder: Boolean = all.isNotEmpty() && all.zipWithNext().all { (a, b) -> b.offset >= a.end }

    /**
     * The whole stored payload, as it streams in, decrypted one segment at a time under each one's IV, so no segment's
     * padding or first block is lost at a boundary. Bytes outside every segment are dropped. Needs [inOrder].
     */
    fun decrypt(stored: Flow<ByteArray>, key: SecureByteArray): Flow<ByteArray> = flow {
        check(inOrder) { "segments out of order" }
        val cbc = AesCbc.streamDecryptor(key, all.first().iv)
        var at = 0L
        var index = 0
        stored.collect { chunk ->
            val end = at + chunk.size
            while (index < all.size) {
                val segment = all[index]
                val from = maxOf(segment.offset, at)
                val to = minOf(segment.end, end)
                if (from < to) {
                    val part = if (from == at && to == end) chunk else chunk.copyOfRange((from - at).toInt(), (to - at).toInt())
                    cbc.update(part).takeIf { it.isNotEmpty() }?.let { emit(it) }
                }
                if (segment.end > end) break
                cbc.finish()?.let { emit(it) }
                all.getOrNull(++index)?.let { cbc.restart(it.iv) }
            }
            at = end
        }
        check(index == all.size) { "the payload ended inside segment ${index + 1} of ${all.size}" }
    }

    /** Up to [length] bytes from [start], within the one segment holding it: decrypted, it no longer fills its range. */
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
        val IV = Regex("""IV=0[xX]([0-9a-fA-F]{1,32})(?![0-9a-fA-F])""")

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
