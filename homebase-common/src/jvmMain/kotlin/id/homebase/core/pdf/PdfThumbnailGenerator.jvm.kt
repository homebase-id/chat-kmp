package id.homebase.core.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

actual suspend fun generatePdfThumbnailFromFile(filePath: String, maxWidth: Int): PdfThumbnailResult? {
    // PDFBox clamps a zero or negative DPI to a 1-pixel image instead of failing.
    if (maxWidth <= 0) return null
    return try {
        Loader.loadPDF(java.io.File(filePath)).use { document ->
            val pageCount = document.numberOfPages
            val renderer = PDFRenderer(document)
            val page = document.getPage(0)
            thumbnailHeight(page.mediaBox.width.toDouble(), page.mediaBox.height.toDouble(), maxWidth)
            val scale = maxWidth.toFloat() / page.mediaBox.width
            val dpi = scale * 72f
            val image = renderer.renderImageWithDPI(0, dpi, ImageType.RGB)
            val output = ByteArrayOutputStream()
            ImageIO.write(image, "JPEG", output)
            PdfThumbnailResult(
                thumbnailBytes = output.toByteArray(),
                pageCount = pageCount,
            )
        }
    } catch (_: Exception) {
        null
    }
}

actual suspend fun generatePdfThumbnail(bytes: ByteArray, maxWidth: Int): PdfThumbnailResult? {
    if (maxWidth <= 0) return null
    return try {
        Loader.loadPDF(bytes).use { document ->
            val pageCount = document.numberOfPages
            val renderer = PDFRenderer(document)
            val page = document.getPage(0)
            thumbnailHeight(page.mediaBox.width.toDouble(), page.mediaBox.height.toDouble(), maxWidth)
            val scale = maxWidth.toFloat() / page.mediaBox.width
            val dpi = scale * 72f
            val image = renderer.renderImageWithDPI(0, dpi, ImageType.RGB)
            val output = ByteArrayOutputStream()
            ImageIO.write(image, "JPEG", output)
            PdfThumbnailResult(
                thumbnailBytes = output.toByteArray(),
                pageCount = pageCount,
            )
        }
    } catch (_: Exception) {
        null
    }
}
