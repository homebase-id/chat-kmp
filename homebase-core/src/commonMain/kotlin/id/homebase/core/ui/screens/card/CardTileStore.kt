package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.ImageBitmap
import co.touchlab.kermit.Logger
import coil3.disk.DiskCache
import id.homebase.api.client.cache.clearIncludingOrphans
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.file.CacheAudit
import id.homebase.api.file.systemFileSystem
import id.homebase.api.image.ArgbImage
import id.homebase.api.image.ImageUtils
import id.homebase.api.image.toImageBitmap
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

class StoredTile(val payloadHash: String, val image: ImageBitmap)

internal fun CardPayload.tileHash(): String = toJson().encodeUtf8().sha256().hex()

// On web the file system is in memory, so there the tiles last as long as the page.
class CardTileStore(
    directory: Path,
    private val fileSystem: FileSystem = systemFileSystem,
) {
    constructor(cacheDirectory: String) : this("$cacheDirectory/${CacheAudit.CARD_TILES_DIR_NAME}".toPath())

    private val disk = DiskCache.Builder()
        .directory(directory)
        .fileSystem(fileSystem)
        .maxSizeBytes(MAX_BYTES)
        .build()
    private val mutex = Mutex()

    // Bumped by clear(); a write that started before it (a capture ending at logout) is dropped.
    @Volatile
    private var generation = 0

    // Keyed by owner, so one identity's tiles never show for another.
    suspend fun read(owner: String): Map<String, StoredTile> = guarded(emptyMap()) {
        readIndex().mapNotNull { (entry, hash) ->
            val key = entry.removePrefix("$owner/").takeIf { it != entry } ?: return@mapNotNull null
            val png = disk.openSnapshot(entry)?.use { fileSystem.read(it.data) { readByteArray() } } ?: return@mapNotNull null
            png.toImageBitmap()?.let { key to StoredTile(hash, it) }
        }.toMap()
    }

    suspend fun write(owner: String, key: String, payloadHash: String, image: ImageBitmap) {
        val started = generation
        guarded(Unit) {
            if (started != generation) return@guarded
            val pixels = IntArray(image.width * image.height).also { image.readPixels(it) }
            if (put("$owner/$key", ImageUtils.encodeArgbToPng(ArgbImage(pixels, image.width, image.height)))) {
                saveIndex(readIndex() + ("$owner/$key" to payloadHash))
            }
        }
    }

    suspend fun retain(owner: String, keys: Set<String>) = guarded(Unit) {
        val index = readIndex()
        val gone = index.keys - keys.mapTo(mutableSetOf()) { "$owner/$it" }
        if (gone.isEmpty()) return@guarded
        gone.forEach { disk.remove(it) }
        saveIndex(index - gone)
    }

    suspend fun clear() = guarded(Unit) {
        generation++
        disk.clearIncludingOrphans()
    }

    private fun readIndex(): Map<String, String> =
        disk.openSnapshot(INDEX_KEY)?.use { fileSystem.read(it.data) { readUtf8() } }
            ?.let { OdinSystemSerializer.deserialize<Map<String, String>>(it) }.orEmpty()

    private fun saveIndex(index: Map<String, String>) {
        put(INDEX_KEY, OdinSystemSerializer.serialize(index).encodeToByteArray())
    }

    private fun put(key: String, bytes: ByteArray): Boolean {
        val editor = disk.openEditor(key) ?: return false
        try {
            fileSystem.write(editor.data) { write(bytes) }
            editor.commit()
            return true
        } catch (e: Exception) {
            editor.abort()
            throw e
        }
    }

    private suspend fun <T> guarded(default: T, block: () -> T): T = withContext(ioDispatcher) {
        mutex.withLock {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "card tile store failed" }
                default
            }
        }
    }

    private companion object {
        const val TAG = "CardTileStore"
        const val INDEX_KEY = "index"
        const val MAX_BYTES = 10L * 1024 * 1024
    }
}
