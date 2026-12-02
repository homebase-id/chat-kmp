package id.homebase.api.file

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

// A picked file can reach the provider as a file:// URL; its ranges read as from the plain path.
class IosFileUrlRangesTest {
    @Test
    fun aFileUrlIsReadInRangesLikeItsPath() = runTest {
        val path = NSTemporaryDirectory() + "ranges-" + NSUUID().UUIDString
        val bytes = ByteArray(1000) { it.toByte() }
        FileSystem.SYSTEM.write(path.toPath()) { write(bytes) }
        try {
            val provider = IOSFileOperationsProvider()
            val url = "file://$path"
            provider.openRanges(url).use { assertContentEquals(bytes.copyOfRange(100, 300), it.read(100, 200)) }
            assertContentEquals(bytes.copyOfRange(5, 15), provider.readFileRange(url, 5, 10))
            assertEquals(1000L, provider.getFileSize(url))
        } finally {
            FileSystem.SYSTEM.delete(path.toPath())
        }
    }
}
