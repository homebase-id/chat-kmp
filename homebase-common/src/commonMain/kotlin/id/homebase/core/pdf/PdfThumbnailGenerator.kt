package id.homebase.core.pdf

/** Page-one render width for Vault cards and file-list previews; chat renders wider for its thumbnail ladder. */
const val PDF_CARD_RENDER_WIDTH = 320

/** [thumbnailBytes] is a JPEG of the first page; [pageCount] is the page count of the whole document. */
data class PdfThumbnailResult(
    val thumbnailBytes: ByteArray?,
    val pageCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as PdfThumbnailResult
        if (thumbnailBytes != null) {
            if (other.thumbnailBytes == null) return false
            if (!thumbnailBytes.contentEquals(other.thumbnailBytes)) return false
        } else if (other.thumbnailBytes != null) return false
        return pageCount == other.pageCount
    }

    override fun hashCode(): Int {
        var result = thumbnailBytes?.contentHashCode() ?: 0
        result = 31 * result + pageCount
        return result
    }
}

/**
 * JPEG thumbnail of page one of the PDF in [bytes], [maxWidth] pixels wide with the page's
 * aspect ratio (narrower for a page that would be too tall for memory), at about 80% quality, plus the document's page count. Blocking except on web,
 * which suspends while pdf.js renders: call off the main thread. Returns null instead of
 * throwing for anything unusable: empty or non-PDF bytes, a PDF with no pages, a
 * password-protected PDF, a [maxWidth] of 0 or less.
 */
expect suspend fun generatePdfThumbnail(bytes: ByteArray, maxWidth: Int): PdfThumbnailResult?

private const val MAX_HEIGHT = 16_000

/** Bounds the height: running out of memory is an error, which no renderer catches. */
internal fun thumbnailScale(pageWidth: Double, pageHeight: Double, maxWidth: Int): Double {
    require(pageWidth > 0 && pageHeight > 0) { "Page of $pageWidth x $pageHeight" }
    return minOf(maxWidth / pageWidth, MAX_HEIGHT / pageHeight)
}

/** As [generatePdfThumbnail] for the PDF at [filePath]; a missing or unreadable file also gives null. */
expect suspend fun generatePdfThumbnailFromFile(filePath: String, maxWidth: Int): PdfThumbnailResult?
