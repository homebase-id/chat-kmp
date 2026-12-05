package id.homebase.upload

import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.api.image.MediaQuality
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MediaExportTest {
    private val fileOps = JvmFileOperationsProvider()
    private val gpsMarker = "7749".encodeToByteArray()
    private val scanData = ByteArray(96) { (it % 241).toByte() }

    private fun geotaggedJpeg(): ByteArray {
        fun seg(marker: Int, payload: ByteArray): ByteArray {
            val len = payload.size + 2
            return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + payload
        }
        val exif = "Exif".encodeToByteArray() + byteArrayOf(0, 0) + byteArrayOf(
            0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00,
            0x02, 0x00,
            0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0x00,
            0x25, 0x88.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00, 0x26, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x01, 0x00,
            0x02, 0x00, 0x05, 0x00, 0x01, 0x00, 0x00, 0x00,
        ) + gpsMarker + byteArrayOf(0x00, 0x00, 0x00, 0x00)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + seg(0xE1, exif) + seg(0xDB, ByteArray(65) { 3 }) +
            seg(0xC0, byteArrayOf(8, 0, 16, 0, 16, 1, 0x11, 0)) +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0x3F, 0) + scanData +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun ByteArray.has(needle: ByteArray) = (0..size - needle.size).any { i -> needle.indices.all { this[i + it] == needle[it] } }

    private suspend fun temp(bytes: ByteArray, suffix: String) = fileOps.writeBytesToTempFile(bytes, "export_test_", suffix)

    @Test
    fun anOriginalWithoutItsLocationIsTheFileScrubbedAndWithItTheFileItself() = runTest {
        val source = temp(geotaggedJpeg(), ".jpg")
        val stripped = MediaExport.image(source, "image/jpeg", MediaQuality.ORIGINAL, MetadataPolicy.STRIP, fileOps)
        val sent = File(stripped.path).readBytes()
        assertNotEquals(source, stripped.path)
        assertFalse(sent.has(gpsMarker), "no GPS")
        assertTrue(sent.has(scanData), "the picture itself untouched")

        val kept = MediaExport.image(source, "image/jpeg", MediaQuality.ORIGINAL, MetadataPolicy.KEEP, fileOps)
        assertEquals(source, kept.path, "the file as it is")
    }

    @Test
    fun aFileTheScrubberCantReadIsRefusedRatherThanSentWithItsLocation() = runTest {
        val gif = temp("GIF89a".encodeToByteArray() + ByteArray(32) + gpsMarker, ".gif")
        assertFailsWith<MediaExport.MetadataKept> { MediaExport.image(gif, "image/gif", MediaQuality.ORIGINAL, MetadataPolicy.STRIP, fileOps) }
    }

    @Test
    fun aSizeThatCantBeMadeIsRefusedRatherThanSendingTheOriginal() = runTest {
        val garbage = temp(ByteArray(64) { 7 }, ".jpg")
        assertFailsWith<MediaExport.NoSmallerCopy> { MediaExport.image(garbage, "image/jpeg", MediaQuality.HD, MetadataPolicy.KEEP, fileOps) }
    }
}
