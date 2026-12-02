@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package id.homebase.core.diagnostics

import id.homebase.api.diagnostics.ImageIOEncoder
import id.homebase.api.image.ImageMetadata
import id.homebase.api.image.readImageMetadata
import kotlin.math.abs
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGImageRef
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.ImageIO.kCGImagePropertyExifDateTimeOriginal
import platform.ImageIO.kCGImagePropertyExifDictionary
import platform.ImageIO.kCGImagePropertyGPSDictionary
import platform.ImageIO.kCGImagePropertyGPSLatitude
import platform.ImageIO.kCGImagePropertyGPSLatitudeRef
import platform.ImageIO.kCGImagePropertyGPSLongitude
import platform.ImageIO.kCGImagePropertyGPSLongitudeRef

private const val CHECK_EXIF_DATE = "2024:05:17 10:30:00"
private const val CHECK_EXIF_LAT = 55.6761
private const val CHECK_EXIF_LON = 12.5683

internal fun encodeJpegWithExif(image: CGImageRef): NSData = ImageIOEncoder.encode(
    ImageIOEncoder.JPEG,
    listOf(image),
    metadata = mapOf(
        kCGImagePropertyExifDictionary to mapOf(kCGImagePropertyExifDateTimeOriginal.ns to CHECK_EXIF_DATE),
        kCGImagePropertyGPSDictionary to mapOf(
            kCGImagePropertyGPSLatitude.ns to CHECK_EXIF_LAT,
            kCGImagePropertyGPSLatitudeRef.ns to "N",
            kCGImagePropertyGPSLongitude.ns to CHECK_EXIF_LON,
            kCGImagePropertyGPSLongitudeRef.ns to "E",
        ),
    ),
)

private val CFStringRef?.ns: Any get() = CFBridgingRelease(CFRetain(this))!!

internal fun requireExifKept(copy: ByteArray, original: ByteArray, what: String) {
    val expected = checkNotNull(readImageMetadata(original)) { "the original has no readable EXIF" }
    require(expected.capturedAt != null && expected.latitude != null && expected.longitude != null) {
        "the original has no capture date and GPS to compare: $expected"
    }
    val actual = readImageMetadata(copy)
    require(actual != null && actual.sameDateAndPlace(expected)) {
        "$what lost the original's EXIF: capture date ${actual?.capturedAt} against ${expected.capturedAt}, " +
            "GPS ${actual?.latitude},${actual?.longitude} against ${expected.latitude},${expected.longitude}"
    }
}

private fun ImageMetadata.sameDateAndPlace(o: ImageMetadata) =
    capturedAt == o.capturedAt && close(latitude, o.latitude) && close(longitude, o.longitude)

private fun close(a: Double?, b: Double?) = a != null && b != null && abs(a - b) < 1e-4
