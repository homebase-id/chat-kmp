package id.homebase.core.feed.services

import co.touchlab.kermit.Logger
import coil3.disk.DiskCache
import id.homebase.api.client.cache.clearIncludingOrphans
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.file.CacheAudit
import id.homebase.api.file.systemFileSystem
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * The author's comment files for public followed posts, in Coil's DiskCache like the profile and file caches,
 * never in the database. A thread not read or written for [ExpireAfter] is deleted by the sweep that runs on
 * the first use after launch; a post older than [MaxPostAge] is not kept. On web the file system is in
 * memory, so there the cache lasts as long as the page.
 */
class PeerCommentsDiskCache(
    directory: Path,
    private val fileSystem: FileSystem = systemFileSystem,
    private val clock: Clock = Clock.System,
) {
    constructor(cacheDirectory: String) : this("$cacheDirectory/${CacheAudit.FEED_COMMENTS_DIR_NAME}".toPath())

    companion object {
        private const val TAG = "PeerCommentsDiskCache"
        private const val MaxBytes = 20L * 1024 * 1024
        // Coil's DiskCache can't list its keys, so the last access of every thread is kept in one entry.
        private const val IndexKey = "index"
        val ExpireAfter = 7.days
        val MaxPostAge = 30.days
        // A read only rewrites the index once this much has passed, far below ExpireAfter.
        private val TouchEvery = 1.hours
    }

    private val disk = DiskCache.Builder()
        .directory(directory)
        .fileSystem(fileSystem)
        .maxSizeBytes(MaxBytes)
        .build()
    private val mutex = Mutex()
    private var accessedAtMs: MutableMap<String, Long>? = null

    // Bumped by [clear]; a write from a load that started before it (a logout mid-fetch) is dropped.
    @Volatile
    var generation = 0
        private set

    suspend fun read(postId: Uuid): List<HomebaseFile>? = guarded(null) { index ->
        val key = postId.toHexString()
        val json = disk.openSnapshot(key)?.use { fileSystem.read(it.data) { readUtf8() } }
            ?: return@guarded null
        if (nowMs() - (index[key] ?: 0L) >= TouchEvery.inWholeMilliseconds) touch(index, key)
        OdinSystemSerializer.deserialize<List<HomebaseFile>>(json)
    }

    suspend fun write(postId: Uuid, postCreatedMs: Long, files: List<HomebaseFile>, generation: Int) =
        guarded(Unit) { index ->
            if (generation != this.generation) return@guarded
            val key = postId.toHexString()
            if (nowMs() - postCreatedMs > MaxPostAge.inWholeMilliseconds) {
                disk.remove(key)
                if (index.remove(key) != null) saveIndex(index)
                return@guarded
            }
            putString(key, OdinSystemSerializer.serialize(files))
            touch(index, key)
        }

    suspend fun clear() = withContext(ioDispatcher) { clearLocked() }

    private suspend fun clearLocked() = mutex.withLock {
        generation++
        accessedAtMs = mutableMapOf()
        try {
            disk.clearIncludingOrphans()
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "clear failed" }
        }
    }

    private suspend fun <T> guarded(default: T, block: (MutableMap<String, Long>) -> T): T =
        withContext(ioDispatcher) {
            mutex.withLock {
                try {
                    block(accessedAtMs ?: loadAndSweep().also { accessedAtMs = it })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = TAG, throwable = e) { "disk cache failed" }
                    default
                }
            }
        }

    private fun loadAndSweep(): MutableMap<String, Long> {
        val json = disk.openSnapshot(IndexKey)?.use { fileSystem.read(it.data) { readUtf8() } }
        val stored = try {
            json?.let { OdinSystemSerializer.deserialize<Map<String, Long>>(it) }.orEmpty()
        } catch (e: IllegalArgumentException) {
            // Without a readable index nothing would ever expire, so start over.
            Logger.w(tag = TAG, throwable = e) { "unreadable index, clearing" }
            disk.clearIncludingOrphans()
            emptyMap()
        }
        val cutoff = nowMs() - ExpireAfter.inWholeMilliseconds
        val index = stored.filterValues { it >= cutoff }.toMutableMap()
        val expired = stored.keys - index.keys
        expired.forEach { disk.remove(it) }
        if (expired.isNotEmpty()) saveIndex(index)
        return index
    }

    private fun touch(index: MutableMap<String, Long>, key: String) {
        index[key] = nowMs()
        saveIndex(index)
    }

    private fun saveIndex(index: Map<String, Long>) = putString(IndexKey, OdinSystemSerializer.serialize(index))

    private fun putString(key: String, value: String) {
        val editor = disk.openEditor(key) ?: return
        try {
            fileSystem.write(editor.data) { writeUtf8(value) }
            editor.commit()
        } catch (e: Exception) {
            editor.abort()
            throw e
        }
    }

    private fun nowMs() = clock.now().toEpochMilliseconds()
}
