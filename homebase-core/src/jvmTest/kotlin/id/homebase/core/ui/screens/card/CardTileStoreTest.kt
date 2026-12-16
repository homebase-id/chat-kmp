package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.asComposeImageBitmap
import id.homebase.api.storage.SecureRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.jetbrains.skia.Bitmap

class CardTileStoreTest {

    private class FakeKeyStorage : TileKeyStorage {
        var value: String? = null
        override fun read(): SecureRead = value?.let(SecureRead::Found) ?: SecureRead.Missing
        override fun put(value: String) {
            this.value = value
        }
        override fun remove() {
            value = null
        }
    }

    private val fileSystem = FakeFileSystem()
    private val directory = "/tiles".toPath()
    private val keys = FakeKeyStorage()

    private val store = CardTileStore(directory, fileSystem, keys)

    private fun tile() = Bitmap().apply { allocN32Pixels(3, 2) }.asComposeImageBitmap()

    private val pngSignature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).toByteString()

    // DiskCache names an entry's files after the sha256 of its key.
    private fun filesOf(entry: String) =
        fileSystem.list(directory).filter { it.name.startsWith(entry.encodeUtf8().sha256().hex()) }

    @Test
    fun aTileIsStoredEncryptedReadsBackAndATamperedOneIsDropped() = runTest {
        store.write("frodo.dotyou.cloud", "public", "hash-1", tile())
        store.write("frodo.dotyou.cloud", "friends", "hash-2", tile())

        val onDisk = filesOf("frodo.dotyou.cloud/public").map { fileSystem.read(it) { readByteString() } }
        assertTrue(onDisk.isNotEmpty())
        assertFalse(onDisk.any { it.indexOf(pngSignature) >= 0 })

        val read = store.read("frodo.dotyou.cloud")
        assertEquals("hash-1", read["public"]?.payloadHash)
        assertEquals(3, read["public"]?.image?.width)
        assertEquals(setOf("public", "friends"), read.keys)

        for (file in filesOf("frodo.dotyou.cloud/public")) {
            val bytes = fileSystem.read(file) { readByteArray() }
            if (bytes.isEmpty()) continue
            bytes[bytes.size - 1] = (bytes.last().toInt() xor 1).toByte()
            fileSystem.write(file) { write(bytes) }
        }

        assertEquals(setOf("friends"), store.read("frodo.dotyou.cloud").keys)
    }
}
