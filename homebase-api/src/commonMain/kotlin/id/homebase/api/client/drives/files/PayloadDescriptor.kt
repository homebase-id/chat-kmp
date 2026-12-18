package id.homebase.api.client.drives.files

import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.LenientBase64BytesSerializer
import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.image.ImageSize
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.aspectRatio
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.video.VideoMetadata
import kotlinx.serialization.Serializable

const val HLS_PLAYLIST_CONTENT_TYPE = "application/vnd.apple.mpegurl"

@Serializable
@Immutable
data class PayloadDescriptor(
    val key: String,
    val contentType: String? = null,
    val thumbnails: List<ThumbnailDescriptor>? = null,
    @Serializable(with = LenientBase64BytesSerializer::class) val iv: Base64Bytes? = null,
    val bytesWritten: Long? = null,
    val lastModified: Long? = null,
    val descriptorContent: String? = null,
    val previewThumbnail: ThumbnailDescriptor? = null,
    val uid: Long? = null,
    val hash: PayloadHash? = null,
    // Add fields as needed
) {
    /** Which upload of this payload: odin-core can overwrite a payload under its key, and every upload gets a new uid. */
    val version: Long? get() = uid ?: lastModified

    fun isInternalDescriptor(): Boolean =
        key.startsWith(HomebaseProtocol.PayloadDescriptorKeyPrefix) || key.startsWith(HomebaseProtocol.PlaylistPayloadKeyPrefix) ||
            key.startsWith(HomebaseProtocol.PlayableCopyKeyPrefix)

    /** The payload to play for this one: its playable copy when it is an untouched original (UPLOADS.md section 3.6). */
    fun playableCopyKey(): String? = current?.video?.playableCopyKey

    /** The other payloads of its file this one names, which travel with it: a video's playlist and playable copy, or an older video's overflow. */
    fun namedPayloadKeys(): List<String> {
        val content = descriptorContent ?: return emptyList()
        if (DescriptorContentV1.isCurrentFormat(content)) return listOfNotNull(current?.video?.playlistKey, current?.video?.playableCopyKey)
        val stub = runCatching { OdinSystemSerializer.deserialize<VideoMetadata>(content) }.getOrNull() ?: return emptyList()
        return listOfNotNull(stub.key.takeIf { !stub.isDescriptorContentComplete && it.isNotEmpty() && it != key })
    }

    fun playableCopyIn(payloads: List<PayloadDescriptor>): PayloadDescriptor? =
        playableCopyKey()?.let { copy -> payloads.firstOrNull { it.key == copy } }

    fun playableIn(payloads: List<PayloadDescriptor>): PayloadDescriptor = playableCopyIn(payloads) ?: this

    fun keyEquals(otherKey: String): Boolean {
        return key.equals(otherKey, ignoreCase = true)
    }

    // Parsed once per payload: bubbles and list rows ask on every recomposition.
    private val current: DescriptorContentV1? by lazy(LazyThreadSafetyMode.PUBLICATION) { descriptorContent?.let(DescriptorContentV1::parseOrNull) }
    private val info: DescriptorContent by lazy(LazyThreadSafetyMode.PUBLICATION) { parseDescriptorContent() }

    fun descriptorInfo(): DescriptorContent = info

    private fun parseDescriptorContent(): DescriptorContent {
        // Current format this client can't read: Empty, so the JSON never shows up as a name.
        if (descriptorContent?.let(DescriptorContentV1::isCurrentFormat) == true) {
            return current?.toDescriptorContent() ?: DescriptorContent.Empty
        }
        return when {
            descriptorContent == null -> {
                DescriptorContent.Empty
            }

            isAudio() -> {
                try {
                    val audioDescriptor =
                        OdinSystemSerializer.deserialize<DescriptorContent.AudioFile>(
                            descriptorContent
                        )
                    DescriptorContent.AudioFile(
                        name = audioDescriptor.name,
                        lengthSeconds = audioDescriptor.lengthSeconds
                    )
                } catch (e: Exception) {
                    Logger.w("PayloadFile.descriptorInfo", e)
                    DescriptorContent.Empty
                }

            }

            contentType == "text/markdown" -> {
                DescriptorContent.NoteFile(preview = descriptorContent)
            }

            contentType?.startsWith("video/") == true -> {
                try {
                    OdinSystemSerializer.deserialize<VideoMetadata>(descriptorContent).toVideoFile(name = null)
                } catch (e: Exception) {
                    Logger.w("PayloadFile.descriptorInfo", e)
                    DescriptorContent.Empty
                }
            }

            isImage() -> {
                // Image payloads historically wrote descriptorContent = "" (no info).
                // We now optionally store a tiny {"isSticker":true} object here. Blank /
                // legacy / malformed all fall back to a non-sticker ImageFile so an older
                // or corrupt descriptor never throws at render and never strips a photo's
                // backdrop (opaque is the safe default). Mirrors the audio/video
                // parse-failure contract above.
                //
                // Single-payload link-preview (chat_links) and location-preview (chat_loc)
                // bubbles ALSO carry an image/* contentType but store a JSON *array* in
                // descriptorContent — not an {"isSticker":...} object. Only attempt the
                // ImageFile deserialize when the content actually looks like a JSON object,
                // so the expected blank/array case is silent (no redundant parse, no warning
                // log on the recomposition hot path) while genuine "looks like an object but
                // failed to parse" corruption is still logged.
                if (descriptorContent.trimStart().startsWith("{")) {
                    try {
                        OdinSystemSerializer.deserialize<DescriptorContent.ImageFile>(
                            descriptorContent
                        )
                    } catch (e: Exception) {
                        Logger.w("PayloadFile.descriptorInfo", e)
                        DescriptorContent.ImageFile(isSticker = false)
                    }
                } else {
                    DescriptorContent.ImageFile(isSticker = false)
                }
            }

            else -> DescriptorContent.File(name = descriptorContent)
        }
    }

    private fun DescriptorContentV1.toDescriptorContent(): DescriptorContent = when (kind) {
        DescriptorContentV1.Kind.IMAGE, DescriptorContentV1.Kind.STICKER -> DescriptorContent.ImageFile(
            isSticker = kind == DescriptorContentV1.Kind.STICKER,
            format = contentType,
            quality = quality?.mediaQuality,
            pixelWidth = pixelWidth,
            pixelHeight = pixelHeight,
            name = name,
            original = original?.let { it == 1 },
        )
        DescriptorContentV1.Kind.VIDEO ->
            toVideoMetadata(key, contentType, playlist = null)?.toVideoFile(name, original?.let { it == 1 }) ?: DescriptorContent.Empty
        DescriptorContentV1.Kind.AUDIO -> DescriptorContent.AudioFile(name = name, lengthSeconds = lengthSeconds ?: 0)
        DescriptorContentV1.Kind.FILE -> DescriptorContent.File(name = name.orEmpty())
        // Link and location previews carry an image content type and render as images, as before.
        DescriptorContentV1.Kind.APP -> when {
            contentType == "text/markdown" -> DescriptorContent.NoteFile(preview = appContent)
            isImage() -> DescriptorContent.ImageFile()
            else -> DescriptorContent.Empty
        }
    }

    // Link, location and note previews: `x` in the current format, the whole string in older ones.
    fun appContent(): String? = descriptorContent?.let { content ->
        if (DescriptorContentV1.isCurrentFormat(content)) current?.appContent else content
    }

    /** The key header to decrypt this payload with: the file's key, and this payload's own IV when it has one. */
    fun keyHeaderIn(file: KeyHeader): KeyHeader = iv?.let { KeyHeader(iv = it.bytes, aesKey = file.aesKey) } ?: file

    fun isImage(): Boolean = contentType?.startsWith("image/") == true

    // A video its sender's platform couldn't open was sent as a file (UPLOADS.md 3.1).
    fun isVideo(): Boolean =
        (contentType?.startsWith("video/") == true || contentType == HLS_PLAYLIST_CONTENT_TYPE) && current?.kind != DescriptorContentV1.Kind.FILE

    fun isVisualMedia(): Boolean = isImage() || isVideo()

    fun isAudio(): Boolean = contentType?.startsWith("audio/") == true

    fun imageFile(): DescriptorContent.ImageFile? = descriptorInfo() as? DescriptorContent.ImageFile

    fun audioLengthSeconds(): Int? =
        (descriptorInfo() as? DescriptorContent.AudioFile)?.lengthSeconds?.takeIf { it > 0 }

    fun filename(): String? {
        return when(val info = descriptorInfo()) {
            is DescriptorContent.AudioFile -> info.name
            DescriptorContent.Empty -> null
            is DescriptorContent.File -> info.name
            // Stickers get a neutral name so a saved sticker doesn't leak the sender's camera-roll name.
            // A re-encoded photo or video saves under its payload key until saving swaps the extension:
            // its picked name would put WebP bytes under .HEIC.
            is DescriptorContent.ImageFile ->
                if (info.isSticker) "StickerFile.${info.fileExtension()}" else info.name?.takeIf { info.original == true }
            is DescriptorContent.NoteFile -> null
            is DescriptorContent.VideoFile -> info.name?.takeIf { info.original == true }
        }
    }
}

private fun VideoMetadata.toVideoFile(name: String?, original: Boolean? = null) = DescriptorContent.VideoFile(
    durationMs = duration.toLong().takeIf { it > 0 },
    isSegmented = isSegmented,
    codec = codec.takeIf { it.isNotBlank() },
    widthPx = widthPx,
    heightPx = heightPx,
    bitDepth = bitDepth,
    isHdr = isHdr,
    videoBitrateBps = videoBitrateBps,
    fileSizeBytes = fileSize,
    mimeType = mimeType,
    name = name,
    original = original,
)

fun List<PayloadDescriptor>.withoutInternalDescriptors(): List<PayloadDescriptor> =
    filterNot { it.isInternalDescriptor() }

sealed interface DescriptorContent {
    data object Empty : DescriptorContent
    data class File(val name: String) : DescriptorContent
    data class NoteFile(val preview: String?) : DescriptorContent
    @Serializable
    data class AudioFile(val name: String?, val lengthSeconds: Int) : DescriptorContent

    /**
     * Per-image descriptor. Rides on the payload's [PayloadDescriptor.descriptorContent]
     * slot (which image payloads otherwise leave blank). [isSticker] marks a transparent
     * cut-out image that should render without the opaque bubble backdrop/clip. [format] is
     * the detected image content type (e.g. "image/png") used only to name a downloaded
     * sticker "StickerFile.<ext>"; null on legacy/blank descriptors and on non-stickers.
     * Additive and backward-compatible: a blank or legacy descriptor parses to
     * `ImageFile(isSticker = false, format = null)` and older receivers ignore [format]
     * (OdinSystemSerializer has ignoreUnknownKeys = true).
     *
     * [quality] is the send quality the sender chose. null means "not recorded" — every
     * image sent before this field shipped, which is why a null must never render as
     * "not HD": that would mislabel every HD photo sent before it.
     */
    @Serializable
    data class ImageFile(
        val isSticker: Boolean = false,
        val format: String? = null,
        val quality: MediaQuality? = null,
        /** The payload's pixel size; null on anything sent before this field shipped. */
        val pixelWidth: Int? = null,
        val pixelHeight: Int? = null,
        val name: String? = null,
        /** The payload data is the sender's file, byte for byte; null when not recorded. */
        val original: Boolean? = null,
    ) : DescriptorContent {
        /**
         * Filename extension for a downloaded sticker, derived from [format]. Defaults to
         * "png" when the format is missing (legacy descriptor) or unrecognised — a sensible
         * neutral default that keeps the sticker viewable.
         */
        fun fileExtension(): String = when (format) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            else -> "png"
        }
    }

    /** Surfaces the bits of a video's [VideoMetadata] that the UI cares about. */
    data class VideoFile(
        val durationMs: Long?,
        val isSegmented: Boolean,
        val codec: String? = null,
        val widthPx: Int = 0,
        val heightPx: Int = 0,
        val bitDepth: Int = 0,
        val isHdr: Boolean = false,
        val videoBitrateBps: Long = 0L,
        val fileSizeBytes: Long = 0L,
        val mimeType: String? = null,
        val name: String? = null,
        val original: Boolean? = null,
    ) : DescriptorContent

    companion object {
        fun descriptorContentFromAudioFile(name: String, lengthSeconds: Int): String {
            return OdinSystemSerializer.serialize(AudioFile(name, lengthSeconds))
        }

        /**
         * Serialize an [ImageFile] descriptor (e.g. `{"isSticker":true,"format":"image/png"}`)
         * for the wire. [format] is the detected image content type — carried so a receiver
         * can name a downloaded sticker "StickerFile.<ext>". [quality] is the chosen send
         * quality; leave it null to record nothing.
         */
        fun descriptorContentFromImage(
            isSticker: Boolean,
            format: String? = null,
            quality: MediaQuality? = null,
            pixelWidth: Int? = null,
            pixelHeight: Int? = null,
        ): String {
            return OdinSystemSerializer.serialize(ImageFile(isSticker, format, quality, pixelWidth, pixelHeight))
        }
    }
}

/** Width over height from the largest thumbnail, which is upright (THUMBNAILS.md) where the payload's own size may be before EXIF rotation. */
fun PayloadDescriptor.uprightAspect(): Float? {
    fun ThumbnailDescriptor.aspect() = ImageSize(pixelWidth ?: 0, pixelHeight ?: 0).aspectRatio
    return thumbnails.orEmpty().filter { it.aspect() != null }.maxByOrNull { it.pixelWidth ?: 0 }?.aspect() ?: previewThumbnail?.aspect()
}
