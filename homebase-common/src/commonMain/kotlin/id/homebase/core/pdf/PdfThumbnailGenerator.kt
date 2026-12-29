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
 * aspect ratio, at about 80% quality, plus the document's page count. Blocking except on web,
 * which suspends while pdf.js renders: call off the main thread. Returns null instead of
 * throwing for anything unusable: empty or non-PDF bytes, a PDF with no pages, a
 * password-protected PDF, a page too tall to hold in memory at that width, a [maxWidth] of 0 or less.
 */
expect suspend fun generatePdfThumbnail(bytes: ByteArray, maxWidth: Int): PdfThumbnailResult?

private const val MAX_PIXELS = 40_000_000

/** Throws for a page that at [maxWidth] would take more memory than a phone has: running out is an error no renderer catches. */
internal fun thumbnailHeight(pageWidth: Double, pageHeight: Double, maxWidth: Int): Int {
    val height = pageHeight * maxWidth / pageWidth
    require(pageWidth > 0 && height >= 1 && height * maxWidth <= MAX_PIXELS) { "Page of $pageWidth x $pageHeight" }
    return height.toInt()
}

/** As [generatePdfThumbnail] for the PDF at [filePath]; a missing or unreadable file also gives null. */
expect suspend fun generatePdfThumbnailFromFile(filePath: String, maxWidth: Int): PdfThumbnailResult?
