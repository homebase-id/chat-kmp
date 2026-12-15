package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.ImageBitmap
import co.touchlab.kermit.Logger
import coil3.disk.DiskCache
import id.homebase.api.client.cache.clearIncludingOrphans
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.crypto.AesGcm
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.file.CacheAudit
import id.homebase.api.file.systemFileSystem
import id.homebase.api.image.ArgbImage
import id.homebase.api.image.ImageUtils
import id.homebase.api.image.toImageBitmap
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.storage.SecureRead
import id.homebase.api.storage.SecureStorage
import kotlin.io.encoding.Base64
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

/** Where the tile key lives; its own entry, so dropping it never touches another secret. */
interface TileKeyStorage {
    fun read(): SecureRead
    fun put(value: String)
    fun remove()
}

object SecureTileKeyStorage : TileKeyStorage {
    private const val KEY = "card_tiles_key"
    override fun read() = SecureStorage.read(KEY)
    override fun put(value: String) = SecureStorage.put(KEY, value)
    override fun remove() = SecureStorage.remove(KEY)
}

// Every file is AES-GCM under a key kept in SecureStorage, so the cache directory alone shows nothing. Where the key
// can't be read, nothing is written and the tiles live in memory only. On web the file system itself is in memory.
class CardTileStore(
    directory: Path,
    private val fileSystem: FileSystem = systemFileSystem,
    private val keyStorage: TileKeyStorage = SecureTileKeyStorage,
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
    private var cachedKey: ByteArray? = null

    // Keyed by owner, so one identity's tiles never show for another.
    suspend fun read(owner: String): Map<String, StoredTile> = guarded(emptyMap()) {
        val tiles = mutableMapOf<String, StoredTile>()
        for ((entry, hash) in readIndex()) {
            val key = entry.removePrefix("$owner/").takeIf { it != entry } ?: continue
            // A tile that can't be read is dropped, so its card is captured again.
            val image = get(entry)?.toImageBitmap()
            if (image == null) disk.remove(entry) else tiles[key] = StoredTile(hash, image)
        }
        tiles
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
        keyStorage.remove()
        cachedKey = null
    }

    private suspend fun readIndex(): Map<String, String> =
        get(INDEX_KEY)?.let { OdinSystemSerializer.deserialize<Map<String, String>>(it.decodeToString()) }.orEmpty()

    private suspend fun saveIndex(index: Map<String, String>) {
        put(INDEX_KEY, OdinSystemSerializer.serialize(index).encodeToByteArray())
    }

    // A missing or unreadable key leaves every stored file unreadable, so they go and a new key starts over.
    private fun key(): ByteArray? = cachedKey ?: when (val stored = keyStorage.read()) {
        is SecureRead.Unavailable -> null
        is SecureRead.Found -> runCatching { Base64.decode(stored.value) }.getOrNull()?.takeIf { it.size == KEY_BYTES } ?: newKey()
        SecureRead.Missing -> newKey()
    }?.also { cachedKey = it }

    private fun newKey(): ByteArray {
        disk.clearIncludingOrphans()
        return ByteArrayUtil.getRndByteArray(KEY_BYTES).also { keyStorage.put(Base64.encode(it)) }
    }

    // The entry name is the associated data, so one entry's file can't stand in for another's.
    private suspend fun get(entry: String): ByteArray? {
        val key = key() ?: return null
        val sealed = disk.openSnapshot(entry)?.use { fileSystem.read(it.data) { readByteArray() } } ?: return null
        if (sealed.size <= IV_BYTES) return null
        return try {
            AesGcm.decrypt(sealed.copyOfRange(IV_BYTES, sealed.size), key, sealed.copyOfRange(0, IV_BYTES), entry.encodeToByteArray())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun put(entry: String, bytes: ByteArray): Boolean {
        val key = key() ?: return false
        val iv = ByteArrayUtil.getRndByteArray(IV_BYTES)
        val sealed = iv + AesGcm.encrypt(bytes, key, iv, entry.encodeToByteArray())
        val editor = disk.openEditor(entry) ?: return false
        try {
            fileSystem.write(editor.data) { write(sealed) }
            editor.commit()
            return true
        } catch (e: Exception) {
            editor.abort()
            throw e
        }
    }

    private suspend fun <T> guarded(default: T, block: suspend () -> T): T = withContext(ioDispatcher) {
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
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
    }
}
