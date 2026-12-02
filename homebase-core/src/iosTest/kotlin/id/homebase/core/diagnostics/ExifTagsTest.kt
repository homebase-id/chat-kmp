@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.diagnostics

import id.homebase.api.foundation.toByteArray
import id.homebase.core.image.CG_BGRA_PREMUL_BITMAP_INFO
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import kotlin.test.Test
import kotlin.test.assertFailsWith

class ExifTagsTest {
    private fun image() = checkNotNull(
        CGBitmapContextCreate(null, 8u, 8u, 8u, 0u, CGColorSpaceCreateDeviceRGB(), CG_BGRA_PREMUL_BITMAP_INFO)
            ?.let { CGBitmapContextCreateImage(it) },
    )

    @Test
    fun aCopyWithTheOriginalsDateAndGpsPasses() {
        val original = encodeJpegWithExif(image()).toByteArray()
        requireExifKept(original, original, "the copy")
    }

    @Test
    fun aCopyWithNoExifFails() {
        val original = encodeJpegWithExif(image()).toByteArray()
        val stripped = checkNotNull(UIImageJPEGRepresentation(UIImage.imageWithCGImage(image()), 0.9)).toByteArray()
        assertFailsWith<IllegalArgumentException> { requireExifKept(stripped, original, "the copy") }
    }
}
