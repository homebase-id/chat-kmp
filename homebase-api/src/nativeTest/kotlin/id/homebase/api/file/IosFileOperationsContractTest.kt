package id.homebase.api.file

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.readByteArray
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class IosFileOperationsContractTest : FileOperationsContractTest() {
    private val dir = NSTemporaryDirectory() + "contract-" + NSUUID().UUIDString

    override fun provider(): FileOperationsProvider = IOSFileOperationsProvider()
    override fun tempDir(): String = dir
    override fun cleanupTempDir() {
        NSFileManager.defaultManager.removeItemAtPath(dir, null)
    }

    @Test
    fun aFileUrlIsReadLikeItsPath() = runTest {
        val path = "$dir/two #reads"
        val bytes = ByteArray(1000) { it.toByte() }
        FileSystem.SYSTEM.createDirectories(dir.toPath())
        FileSystem.SYSTEM.write(path.toPath()) { write(bytes) }
        val provider = IOSFileOperationsProvider()
        for (url in listOf("file://${path.replace(" ", "%20").replace("#", "%23")}", "file://$path")) {
            assertEquals(path, plainFilePath(url), url)
            assertEquals(path, nsFileUrl(url).path, url)
            assertReadsAsTheFile(provider, url, bytes)
        }
    }

    private suspend fun assertReadsAsTheFile(provider: FileOperationsProvider, url: String, bytes: ByteArray) {
        provider.openRanges(url).use { assertContentEquals(bytes.copyOfRange(100, 300), it.read(100, 200)) }
        assertContentEquals(bytes.copyOfRange(5, 15), provider.readFileRange(url, 5, 10))
        assertEquals(1000L, provider.getFileSize(url))
        assertTrue(provider.sourceExists(url))
        assertContentEquals(bytes, provider.readFileBytes(url))
        assertContentEquals(bytes.copyOf(64), provider.readFileHeaderBytes(url, 64))
        assertContentEquals(bytes, provider.readFileAsFlow(url, 256).toList().reduce(ByteArray::plus))
        provider.openFileInput(url).let {
            assertEquals(1000L, it.size)
            assertContentEquals(bytes, it.block().readByteArray())
        }
    }
}
