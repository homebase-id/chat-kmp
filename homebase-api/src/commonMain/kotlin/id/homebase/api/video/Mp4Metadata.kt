package id.homebase.api.video

import id.homebase.api.image.fourCc
import id.homebase.api.image.parseExifUtcOffset
import id.homebase.api.image.readU16
import id.homebase.api.image.readU32
import id.homebase.api.media.MediaLocation
import id.homebase.api.media.VideoCaptureMetadata

private const val APPLE_LOCATION_KEY = "com.apple.quicktime.location.ISO6709"
private const val APPLE_CREATION_DATE_KEY = "com.apple.quicktime.creationdate"
private const val APPLE_MAKE_KEY = "com.apple.quicktime.make"
private const val APPLE_MODEL_KEY = "com.apple.quicktime.model"
private const val APPLE_LENS_KEY = "com.apple.quicktime.camera.lens_model"
private const val ANDROID_MAKE_KEY = "com.android.manufacturer"
private const val ANDROID_MODEL_KEY = "com.android.model"
private val TRAILING_OFFSET = Regex("""T.*([+-]\d{2}:?\d{2})$""")

/** What a `moov` box's bytes, its header excluded, say about where, when and with what the video was recorded. */
internal fun metadataInMoov(moov: ByteArray): VideoCaptureMetadata {
    val top = mp4Boxes(moov, 0, moov.size)
    val keyed = top.firstOrNull { it.type == "meta" }?.let { metadataKeys(moov, it) }.orEmpty()
    return VideoCaptureMetadata(
        location = keyed[APPLE_LOCATION_KEY]?.let(MediaLocation::parse) ?: udtaLocation(moov, top),
        captureUtcOffset = keyed[APPLE_CREATION_DATE_KEY]?.let(::trailingOffset),
        cameraMake = keyed[APPLE_MAKE_KEY] ?: keyed[ANDROID_MAKE_KEY],
        cameraModel = keyed[APPLE_MODEL_KEY] ?: keyed[ANDROID_MODEL_KEY],
        lensModel = keyed[APPLE_LENS_KEY],
    )
}

// Apple writes "2024-03-15T09:30:45+0100"; EXIF's parser wants the colon. A time in UTC ("Z") says nothing of the place.
private fun trailingOffset(time: String) = TRAILING_OFFSET.find(time)?.groupValues?.get(1)
    ?.let { if (it.length == 5) "${it.take(3)}:${it.drop(3)}" else it }
    ?.let(::parseExifUtcOffset)

private fun udtaLocation(moov: ByteArray, top: List<Mp4Box>): MediaLocation? {
    val udta = top.firstOrNull { it.type == "udta" } ?: return null
    val inUdta = mp4Boxes(moov, udta.start, udta.end)
    inUdta.firstOrNull { it.type == "loci" }?.let { loci(moov, it) }?.let { return it }
    val xyz = inUdta.firstOrNull { it.type == "©xyz" } ?: return null
    // A 16-bit text length and a 16-bit language code, then the text.
    if (xyz.start + 4 > xyz.end) return null
    val length = readU16(moov, xyz.start, little = false)
    val textEnd = minOf(xyz.start + 4 + length, xyz.end)
    return MediaLocation.parse(moov.decodeToString(xyz.start + 4, textEnd))
}

// 3GPP's, which AVAssetWriter writes in an MP4: version and flags, language, a name ending in 0 (UTF-8, or UTF-16
// after a byte-order mark and ending in 0 0), a role byte, then longitude, latitude and altitude in 16.16 fixed point.
private fun loci(b: ByteArray, box: Mp4Box): MediaLocation? {
    var i = box.start + 6
    val utf16 = i + 1 < box.end && b[i] == 0xFE.toByte() && b[i + 1] == 0xFF.toByte()
    if (utf16) {
        while (i + 1 < box.end && (b[i] != 0.toByte() || b[i + 1] != 0.toByte())) i += 2
        i++
    } else {
        while (i < box.end && b[i] != 0.toByte()) i++
    }
    val at = i + 2
    if (at + 12 > box.end) return null
    fun fixed(o: Int) = readU32(b, o, little = false) / 65536.0
    val latitude = fixed(at + 4).takeIf { it in -90.0..90.0 } ?: return null
    val longitude = fixed(at).takeIf { it in -180.0..180.0 } ?: return null
    return MediaLocation(latitude, longitude, fixed(at + 8))
}

// QuickTime metadata: `keys` names each entry, and `ilst` holds the values under 1-based key indexes. Text values only.
private fun metadataKeys(b: ByteArray, meta: Mp4Box): Map<String, String>? {
    // ISO's meta is a full box with 4 bytes of version and flags; QuickTime's isn't.
    val first = if (meta.start + 8 <= meta.end && fourCc(b, meta.start + 4) in setOf("hdlr", "keys", "ilst")) meta.start else meta.start + 4
    val boxes = mp4Boxes(b, first, meta.end)
    val keys = boxes.firstOrNull { it.type == "keys" } ?: return null
    val ilst = boxes.firstOrNull { it.type == "ilst" } ?: return null
    if (keys.start + 8 > keys.end) return null
    val count = readU32(b, keys.start + 4, little = false)
    val names = mutableMapOf<Int, String>()
    var i = keys.start + 8
    for (k in 1..count) {
        if (i + 8 > keys.end) break
        val size = readU32(b, i, little = false)
        if (size < 8 || size > keys.end - i) break
        names[k] = b.decodeToString(i + 8, i + size)
        i += size
    }
    val values = mutableMapOf<String, String>()
    for (item in mp4Boxes(b, ilst.start, ilst.end)) {
        val name = names[readU32(b, item.start - 4, little = false)] ?: continue
        val data = mp4Boxes(b, item.start, item.end).firstOrNull { it.type == "data" } ?: continue
        // A 4-byte type, 1 for UTF-8 or 0 for one the key implies, and a 4-byte locale, then the value.
        if (data.start + 8 > data.end || readU32(b, data.start, little = false) and 0xFFFFFF !in 0..1) continue
        b.decodeToString(data.start + 8, data.end).trim().takeIf { it.isNotEmpty() }?.let { values[name] = it }
    }
    return values
}
