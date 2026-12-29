package id.homebase.core.pdf

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt
import android.graphics.pdf.PdfRenderer as AndroidPdfRenderer

private fun generatePdfThumbnail(renderer: AndroidPdfRenderer, maxWidth: Int): PdfThumbnailResult {
    val page = renderer.openPage(0)
    val bitmap = try {
        val scale = thumbnailScale(page.width.toDouble(), page.height.toDouble(), maxWidth)
        Bitmap.createBitmap((page.width * scale).roundToInt(), (page.height * scale).roundToInt(), Bitmap.Config.ARGB_8888).also {
            it.eraseColor(android.graphics.Color.WHITE)
            page.render(it, null, null, AndroidPdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    } finally {
        page.close()
    }
    val pageCount = renderer.pageCount
    val output = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)
    return PdfThumbnailResult(
        thumbnailBytes = output.toByteArray(),
        pageCount = pageCount,
    )
}

actual suspend fun generatePdfThumbnailFromFile(filePath: String, maxWidth: Int): PdfThumbnailResult? {
    return try {
        val fd = ParcelFileDescriptor.open(File(filePath), ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = AndroidPdfRenderer(fd)
            try {
                generatePdfThumbnail(renderer, maxWidth)
            } finally {
                renderer.close()
            }
        } finally {
            fd.close()
        }
    } catch (_: Exception) {
        null
    }
}

actual suspend fun generatePdfThumbnail(bytes: ByteArray, maxWidth: Int): PdfThumbnailResult? {
    return try {
        val tempFile = File.createTempFile("pdf_thumb_", ".pdf")
        try {
            tempFile.writeBytes(bytes)
            val fd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val renderer = AndroidPdfRenderer(fd)
                try {
                    generatePdfThumbnail(renderer, maxWidth)
                } finally {
                    renderer.close()
                }
            } finally {
                fd.close()
            }
        } finally {
            tempFile.delete()
        }
    } catch (_: Exception) {
        null
    }
}
