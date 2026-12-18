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

    private val lines = playlist.lineSequence().map(String::trim).toList()
    private val segmentAtLine: Map<Int, Int>
    val all: List<Segment>

    init {
        val segments = mutableListOf<Segment>()
        val uriLines = mutableMapOf<Int, Int>()
        var sequence = lines.firstOrNull { it.startsWith(MEDIA_SEQUENCE) }?.removePrefix(MEDIA_SEQUENCE)?.toLongOrNull() ?: 0L
        var keyIv: ByteArray? = null
        var next = 0L
        var pending: Int? = null
        for ((at, line) in lines.withIndex()) {
            if (pending != null && line.isNotEmpty() && !line.startsWith("#")) {
                uriLines[at] = pending
                pending = null
            }
            if (line.startsWith(KEY)) keyIv = IV.find(line)?.groupValues?.get(1)?.padStart(32, '0')?.hexToByteArray()
            if (!line.startsWith(BYTERANGE)) continue
            val spec = line.removePrefix(BYTERANGE).trim()
            val length = spec.substringBefore('@').trim().toLongOrNull()
            val offset = if ('@' in spec) spec.substringAfter('@').trim().toLongOrNull() else next
            if (length == null || length <= 0 || offset == null || offset < 0) {
                Logger.w(tag = TAG) { "skipping a malformed byte range: $line" }
            } else {
                pending = segments.size
                segments += Segment(offset, length, keyIv ?: sequenceIv(sequence))
                next = offset + length
            }
            sequence++
        }
        all = segments
        segmentAtLine = uriLines
    }

    /** The playlist for a player served each segment whole and decrypted at [uri] of its index: no key, no byte ranges. */
    fun decryptedPiecesPlaylist(uri: (Int) -> String): String = lines.mapIndexedNotNull { at, line ->
        when {
            line.startsWith(KEY) || line.startsWith(BYTERANGE) -> null
            else -> segmentAtLine[at]?.let(uri) ?: line
        }
    }.joinToString("\n")

    /** A playlist whose ranges don't decrypt the payload they were read with. */
    class Mismatch(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** The segments tile the payload from its start, whole AES blocks each, so it can be decrypted as it streams in. */
    val streamable: Boolean = all.isNotEmpty() && all.first().offset == 0L && all.all { it.length % 16 == 0L } &&
        all.zipWithNext().all { (a, b) -> b.offset == a.end }

    /**
     * The whole stored payload, as it streams in, decrypted one segment at a time under each one's IV, so no segment's
     * padding or first block is lost at a boundary. Needs [streamable]. A segment that doesn't unpad, or a payload that
     * ends inside one or runs past the last, throws [Mismatch]; a wrong IV only garbles each segment's first block.
     */
    fun decrypt(stored: Flow<ByteArray>, key: SecureByteArray): Flow<ByteArray> = flow {
        check(streamable) { "segments not streamable" }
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
                val last = try {
                    cbc.finish()
                } catch (e: IllegalStateException) {
                    throw Mismatch("segment ${index + 1} of ${all.size} doesn't decrypt", e)
                }
                last?.let { emit(it) }
                all.getOrNull(++index)?.let { cbc.restart(it.iv) }
            }
            if (index == all.size && end > all.last().end) throw Mismatch("the payload runs past its last segment")
            at = end
        }
        if (index < all.size) throw Mismatch("the payload ended inside segment ${index + 1} of ${all.size}")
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
 * [VideoPrefetchDriveAccess.getSegmentDecrypted] under the IV the playlist gives it. A failed read is logged and thrown,
 * for a player that can say why it stopped.
 */
suspend fun VideoPrefetchDriveAccess.readHlsOrThrow(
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
    throw e
}

/** [readHlsOrThrow], with a failed read null. */
suspend fun VideoPrefetchDriveAccess.readHls(
    segments: HlsSegments,
    driveId: Uuid,
    fileId: Uuid,
    key: String,
    keyHeader: KeyHeader,
    start: Long,
    length: Long?,
): ByteArray? = try {
    readHlsOrThrow(segments, driveId, fileId, key, keyHeader, start, length)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
