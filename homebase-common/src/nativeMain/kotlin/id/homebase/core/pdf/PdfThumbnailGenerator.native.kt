@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.pdf

import id.homebase.api.file.nsFileUrl
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawPDFPage
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGDataProviderCreateWithData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGPDFDocumentCreateWithProvider
import platform.CoreGraphics.CGPDFDocumentCreateWithURL
import platform.CoreGraphics.CGPDFDocumentGetNumberOfPages
import platform.CoreGraphics.CGPDFDocumentIsUnlocked
import platform.CoreGraphics.CGPDFDocumentGetPage
import platform.CoreGraphics.CGPDFDocumentRef
import platform.CoreGraphics.CGPDFDocumentRelease
import platform.CoreGraphics.CGPDFPageGetBoxRect
import platform.CoreGraphics.kCGPDFMediaBox
import platform.Foundation.NSData
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import kotlin.math.roundToInt

actual suspend fun generatePdfThumbnailFromFile(filePath: String, maxWidth: Int): PdfThumbnailResult? {
    return try {
        val nsUrl = nsFileUrl(filePath)
        val accessed = nsUrl.startAccessingSecurityScopedResource()
        try {
            val cfUrl = platform.Foundation.CFBridgingRetain(nsUrl)
            try {
                @Suppress("UNCHECKED_CAST")
                val document = CGPDFDocumentCreateWithURL(
                    cfUrl as platform.CoreFoundation.CFURLRef,
                ) ?: return null
                try {
                    renderFirstPageThumbnail(document, maxWidth)
                } finally {
                    CGPDFDocumentRelease(document)
                }
            } finally {
                platform.CoreFoundation.CFRelease(cfUrl)
            }
        } finally {
            if (accessed) nsUrl.stopAccessingSecurityScopedResource()
        }
    } catch (_: Exception) {
        null
    }
}

actual suspend fun generatePdfThumbnail(bytes: ByteArray, maxWidth: Int): PdfThumbnailResult? {
    return try {
        bytes.usePinned { pinned ->
            val provider = CGDataProviderCreateWithData(
                info = null,
                data = pinned.addressOf(0),
                size = bytes.size.toULong(),
                releaseData = null,
            ) ?: return null

            val document = CGPDFDocumentCreateWithProvider(provider)
            CGDataProviderRelease(provider)
            document ?: return null

            try {
                renderFirstPageThumbnail(document, maxWidth)
            } finally {
                CGPDFDocumentRelease(document)
            }
        }
    } catch (_: Exception) {
        null
    }
}

private fun renderFirstPageThumbnail(
    document: CGPDFDocumentRef,
    maxWidth: Int,
): PdfThumbnailResult? {
    if (!CGPDFDocumentIsUnlocked(document)) return null
    val pageCount = CGPDFDocumentGetNumberOfPages(document).toInt()
    val page = CGPDFDocumentGetPage(document, 1u) ?: return null
    val mediaBox = CGPDFPageGetBoxRect(page, kCGPDFMediaBox)
    val pageWidth = mediaBox.useContents { size.width }
    val pageHeight = mediaBox.useContents { size.height }
    val scale = thumbnailScale(pageWidth, pageHeight, maxWidth)
    val bitmapWidth = (pageWidth * scale).roundToInt()
    val bitmapHeight = (pageHeight * scale).roundToInt()

    val colorSpace = CGColorSpaceCreateDeviceRGB()
    try {
        val bytesPerRow = bitmapWidth * 4
        val bitmapData = ByteArray(bytesPerRow * bitmapHeight)

        return bitmapData.usePinned { bmpPinned ->
            val context = CGBitmapContextCreate(
                data = bmpPinned.addressOf(0),
                width = bitmapWidth.toULong(),
                height = bitmapHeight.toULong(),
                bitsPerComponent = 8u,
                bytesPerRow = bytesPerRow.toULong(),
                space = colorSpace,
                bitmapInfo = PDF_BITMAP_INFO,
            ) ?: return null

            CGContextSetRGBFillColor(context, 1.0, 1.0, 1.0, 1.0)
            CGContextFillRect(context, CGRectMake(0.0, 0.0, bitmapWidth.toDouble(), bitmapHeight.toDouble()))
            CGContextScaleCTM(context, scale, scale)
            CGContextDrawPDFPage(context, page)

            val cgImage = CGBitmapContextCreateImage(context)
            CGContextRelease(context)
            cgImage ?: return null

            val uiImage = UIImage(cGImage = cgImage)
            CGImageRelease(cgImage)

            val jpegData = UIImageJPEGRepresentation(uiImage, 0.8)
                ?: return null

            PdfThumbnailResult(
                thumbnailBytes = jpegData.toKotlinByteArray(),
                pageCount = pageCount,
            )
        }
    } finally {
        CGColorSpaceRelease(colorSpace)
    }
}

private fun NSData.toKotlinByteArray(): ByteArray {
    val length = this.length.toInt()
    if (length == 0) return ByteArray(0)
    val result = ByteArray(length)
    result.usePinned { pinned ->
        @Suppress("UNCHECKED_CAST")
        platform.posix.memcpy(pinned.addressOf(0), this.bytes, this.length)
    }
    return result
}
