package id.homebase.api.image

import id.homebase.api.coroutines.cpuDispatcher
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.client.drives.files.ThumbnailFile
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.FileRanges
import id.homebase.api.lib.image.ImageFormatDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.math.max

val tinyThumbSize = ThumbnailInstruction(quality = 76, maxPixelDimension = 20, maxBytes = MAX_TINY_BYTES)

/** Everything made from one image in one decode. [finalImage] is the payload, null where the file itself is. */
class MediaImages(
    val displayedSize: ImageSize,
    val tiny: EmbeddedThumb?,
    val thumbnails: List<ThumbnailFile>,
    val finalImage: RenderedImage?,
    val sourceFormat: String? = null,
    val sourceByteCount: Long? = null,
)

private fun isSvg(bytes: ByteArray): Boolean {
    val header = bytes.take(16).toByteArray().decodeToString().lowercase()
    return header.contains("<svg") || header.contains("<?xml")
}

/**
 * The tiny preview, thumbnails and the final image for [setting].
 * A GIF gets only a tiny, because its animated file is the payload. An SVG can't produce a final image.
 * A [sticker] keeps its file unless it's still and over [STICKER_MAX_EDGE] (THUMBNAILS.md, "The table").
 *
 * Throws on a raster image the platform can't decode; only a bad SVG returns empty, because
 * receivers gate the image block on a `hasImage` flag and no thumb is better than a stuck outbox.
 *
 * With [hdr] (a photo sent as media, not a sticker), the image people look at keeps an HDR gain map at HD and
 * Original (THUMBNAILS.md, "HDR"). Thumbnails made for anything else stay SDR.
 */
suspend fun createMediaImages(
    imageBytes: ByteArray,
    payloadKey: String,
    setting: MediaQuality = MediaQuality.ORIGINAL,
    sticker: Boolean = false,
    hdr: Boolean = false,
): MediaImages = withContext(cpuDispatcher()) {
    if (isSvg(imageBytes)) return@withContext createSvgImages(imageBytes, payloadKey, setting)
    openImageSource(imageBytes).use {
        mediaImagesFrom(it, imageBytes, imageBytes.size.toLong(), payloadKey, setting, sticker, hdr) { range ->
            val size = imageBytes.size.toLong()
            imageBytes.copyOfRange(range.first.coerceIn(0, size).toInt(), (range.last + 1).coerceIn(0, size).toInt())
        }
    }
}

/** [createMediaImages] for the file at [path], which the phones' decoders read without it ever sitting in memory whole. */
suspend fun createMediaImages(
    path: String,
    fileOps: FileOperationsProvider,
    payloadKey: String,
    setting: MediaQuality = MediaQuality.ORIGINAL,
    sticker: Boolean = false,
    hdr: Boolean = false,
): MediaImages = withContext(cpuDispatcher()) {
    suspend fun fromBytes() = createMediaImages(fileOps.readFileBytes(path), payloadKey, setting, sticker, hdr)
    // Opened first: where it can't be, the header read would cost a whole read of its own (a Photos-library asset).
    val file = openImageFile(path, fileOps) ?: return@withContext fromBytes()
    file.use {
        val header = fileOps.readFileHeaderBytes(path)
        if (isSvg(header) || !ImageFormatDetector.answersIsAnimated(header)) return@withContext fromBytes()
        val byteCount = fileOps.getFileSize(path).takeIf { it > 0 }
        // Opened only for a gain map; most photos have none.
        var ranges: FileRanges? = null
        try {
            mediaImagesFrom(it, header, byteCount, payloadKey, setting, sticker, hdr) { range ->
                (ranges ?: fileOps.openRanges(path).also { opened -> ranges = opened }).read(range.first, (range.last - range.first + 1).toInt())
            }
        } finally {
            ranges?.close()
        }
    }
}

// Every check here needs only the header: a GIF keeps its file whether or not it animates.
private suspend fun mediaImagesFrom(
    source: ImageSource,
    header: ByteArray,
    byteCount: Long?,
    payloadKey: String,
    setting: MediaQuality,
    sticker: Boolean,
    hdr: Boolean,
    readRange: suspend (LongRange) -> ByteArray,
): MediaImages {
    val format = contentTypeFromBytes(header)
    val gif = format == "image/gif"
    val animated = gif || ImageFormatDetector.isAnimated(header)
    val keepsItsFile = animated || sticker
    val gainmap = if (hdr && setting.keepsHdr && !keepsItsFile) HdrGainmap.of(header, readRange) ?: HdrGainmap.auxiliaryOf(source) else null
    val media = gainmap.use {
        renderPlanned(source, payloadKey, displayedSize = null, gainmap) { size ->
            val plan = if (sticker && !animated && max(size.pixelWidth, size.pixelHeight) > STICKER_MAX_EDGE) {
                planShrunkSticker(size, setting)
            } else {
                planMediaImages(size, setting, makesFinalImage = !keepsItsFile)
            }
            if (gif) plan.copy(thumbnails = emptyList()) else plan
        }
    }
    // Receivers lay a GIF out from the tiny's size, so it reports the natural one.
    val natural = media.displayedSize
    val tiny = if (gif) media.tiny?.copy(pixelWidth = natural.pixelWidth, pixelHeight = natural.pixelHeight) else media.tiny
    return MediaImages(natural, tiny, media.thumbnails, media.finalImage, format, byteCount)
}

// Vector data is resolution-independent, so a 16x16 favicon still gets its full set of thumbnails:
// it's planned from a render at the largest row rather than from its declared size.
private suspend fun createSvgImages(bytes: ByteArray, payloadKey: String, setting: MediaQuality): MediaImages {
    val natural = getSvgDimensions(bytes) ?: ImageSize(320, 320)
    return try {
        val raster = ImageUtils.rasterizeSvg(bytes, largestThumbnailLongEdge(setting), ImageFormat.PNG, 100)
        openImageSource(raster.bytes).use { source ->
            renderPlanned(source, payloadKey, natural) { planMediaImages(it, setting, makesFinalImage = false) }
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        MediaImages(natural, null, emptyList(), null)
    }
}

private suspend fun renderPlanned(
    source: ImageSource,
    payloadKey: String,
    displayedSize: ImageSize?,
    gainmap: HdrGainmap? = null,
    planFor: (ImageSize) -> MediaImagePlan,
): MediaImages {
    var plan: MediaImagePlan? = null
    val result = renderImages(source, gainmap) { size -> planFor(size).also { plan = it }.toOutputs(keepsHdr = gainmap != null) }
    val thumbnailCount = plan!!.thumbnails.size
    return MediaImages(
        displayedSize = displayedSize ?: result.displayedSize,
        tiny = result.images.last().toEmbedded(),
        thumbnails = result.images.take(thumbnailCount).map { it.toThumbnailFile(payloadKey) },
        finalImage = result.images[thumbnailCount].takeIf { plan.finalImage != null },
    )
}

// The plan's order, which renderPlanned reads back by position: thumbnails, final image, tiny. With [keepsHdr], the
// image people look at keeps HDR: the final image, or at Original, where viewers never step up to the file, the
// largest thumbnail.
private fun MediaImagePlan.toOutputs(keepsHdr: Boolean): List<ImageOutput> = buildList {
    val viewed = if (keepsHdr && finalImage == null) thumbnails.maxByOrNull { it.width * it.height } else null
    thumbnails.forEach {
        add(ImageOutput(it.width, it.height, it.quality, MAX_THUMBNAIL_BYTES, overLimit = OverLimit.SHRINK, rowSize = it.rowSize, keepsHdr = it === viewed))
    }
    finalImage?.let { add(ImageOutput(it.width, it.height, it.quality, Int.MAX_VALUE, keepsHdr = keepsHdr, losslessIfTransparent = it.losslessIfTransparent)) }
    add(tinyOutput(tiny.width, tiny.height))
}

// No quality floor: the server rejects the whole upload over the limit, so the limit wins. And no
// colour profile, because one alone could use up most of the limit.
private fun tinyOutput(width: Int, height: Int) = ImageOutput(
    width,
    height,
    tinyThumbSize.quality,
    tinyThumbSize.maxBytes,
    minQuality = 1,
    keepColorProfile = false,
)

/** Thumbnails only, as Original's rows: for images that aren't the payload, or whose payload stays as it is. */
suspend fun createThumbnails(imageBytes: ByteArray, payloadKey: String): Triple<ImageSize, EmbeddedThumb?, List<ThumbnailFile>> =
    createMediaImages(imageBytes, payloadKey).let { Triple(it.displayedSize, it.tiny, it.thumbnails) }

/** Only the file's embedded preview, sized as the tiny itself. Throws if it can't be made. */
suspend fun createTinyPreview(imageBytes: ByteArray): EmbeddedThumb = withContext(cpuDispatcher()) {
    val source = if (isSvg(imageBytes)) {
        ImageUtils.rasterizeSvg(imageBytes, tinyThumbSize.maxPixelDimension, ImageFormat.PNG, 100).bytes
    } else {
        imageBytes
    }
    renderImages(source) { size ->
        val tiny = planMediaImages(size, MediaQuality.ORIGINAL).tiny
        listOf(tinyOutput(tiny.width, tiny.height))
    }.images.single().toEmbedded()
}

/**
 * One image outside the media table, fitting inside maxPixelDimension on both axes and within
 * maxBytes: profile avatars, which keep their own sizes.
 */
suspend fun createImageThumbnail(
    imageBytes: ByteArray,
    payloadKey: String,
    instruction: ThumbnailInstruction,
    isTinyThumb: Boolean = false
): ThumbnailFile = renderImages(imageBytes) { listOf(instruction.toOutput(it, isTinyThumb)) }
    .images.single().toThumbnailFile(payloadKey)

/** [createImageThumbnail]'s output for [source], to render several in one [renderImages] call. */
fun ThumbnailInstruction.toOutput(source: ImageSize, isTiny: Boolean = false): ImageOutput {
    val (width, height) = calculateTargetDimensions(source.pixelWidth, source.pixelHeight, maxPixelDimension, maxPixelDimension)
    return if (isTiny) tinyOutput(width, height) else ImageOutput(width, height, quality, maxBytes, type)
}

private fun RenderedImage.toEmbedded() = EmbeddedThumb(width, height, "image/webp", Base64Bytes(bytes))

fun RenderedImage.toThumbnailFile(payloadKey: String) = ThumbnailFile(
    pixelWidth = width,
    pixelHeight = height,
    thumbnailBytes = bytes,
    key = payloadKey,
    contentType = format.contentType,
    quality = quality,
)

/**
 * Attempts to extract dimensions from SVG data using basic string parsing
 */
private fun getSvgDimensions(svgData: ByteArray): ImageSize? {
    return try {
        val svgContent = svgData.decodeToString()

        // Look for width and height attributes in the SVG tag
        // Match numbers with optional px/pt/etc suffix
        val widthRegex = """width\s*=\s*["']?(\d+)(?:px)?""".toRegex()
        val heightRegex = """height\s*=\s*["']?(\d+)(?:px)?""".toRegex()

        val widthMatch = widthRegex.find(svgContent)
        val heightMatch = heightRegex.find(svgContent)

        if (widthMatch != null && heightMatch != null) {
            val width = widthMatch.groupValues[1].toIntOrNull()
            val height = heightMatch.groupValues[1].toIntOrNull()

            if (width != null && height != null) {
                return ImageSize(width, height)
            }
        }

        null
    } catch (_: Exception) {
        null
    }
}

// Standard is for small and fast: an HDR copy is 1.5-2x the bytes (MEDIA_BENCHMARKS.md, "HDR photos").
private val MediaQuality.keepsHdr get() = this != MediaQuality.STANDARD
