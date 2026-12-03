package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.api.file.safeDeleteRecursively
import id.homebase.api.file.systemFileSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

/**
 * Reads a [SharedContentDescriptor] from cache storage and provides it for sending.
 * Used by the main app when receiving a handoff from the iOS share extension,
 * and by the Android share activity to serialize/deserialize shared content.
 */
class ShareContentProcessor(
    private val cacheStorage: ShareCacheStorage,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val claimLock = Mutex()
    private val inFlight = MutableStateFlow<Set<String>>(emptySet())

    // A share owns the top-level entries its names start with: its `<shareId>/` directory, or a flat file.
    private fun entriesOf(descriptor: SharedContentDescriptor): Set<String> =
        descriptor.fileNames.map { it.substringBefore('/') }.filter { it.isNotEmpty() }.toSet()

    /**
     * Read the pending descriptor and remove it in one step, so a second trigger for the
     * same share finds nothing. A descriptor [accept] refuses is left in place. The staged
     * files belong to the claimant until it calls [cleanup]; every other share nobody has
     * claimed is deleted here, since its descriptor was replaced or its process is gone.
     */
    suspend fun claimPendingContent(
        accept: (SharedContentDescriptor) -> Boolean = { true },
    ): SharedContentDescriptor? = claimLock.withLock {
        val descriptor = readPendingContent() ?: return@withLock null
        if (!accept(descriptor)) return@withLock null
        inFlight.update { it + entriesOf(descriptor) }
        cacheStorage.clearSharedContentDescriptor()
        sweepUnclaimedShares()
        descriptor
    }

    /**
     * Read the pending shared content descriptor.
     * Returns null if no shared content is waiting.
     */
    fun readPendingContent(): SharedContentDescriptor? {
        return try {
            val raw = cacheStorage.readSharedContent() ?: return null
            json.decodeFromString<SharedContentDescriptor>(raw)
        } catch (e: Exception) {
            Logger.e(tag = "ShareContentProcessor") { "Failed to read shared content: ${e.message}" }
            null
        }
    }

    /**
     * Resolve a shared file name to its full path in the shared files directory.
     */
    fun resolveFilePath(fileName: String): String {
        return "${cacheStorage.getSharedFilesDirectory()}/$fileName"
    }

    /** Delete the files of a claimed share, and nothing of any other share. */
    fun cleanup(descriptor: SharedContentDescriptor) {
        val entries = entriesOf(descriptor)
        inFlight.update { it - entries }
        val root = cacheStorage.getSharedFilesDirectory()
        entries.forEach { safeDeleteRecursively(root, it) }
    }

    fun discardShare(shareId: String) {
        safeDeleteRecursively(cacheStorage.getSharedFilesDirectory(), shareId)
    }

    private fun sweepUnclaimedShares() {
        val root = cacheStorage.getSharedFilesDirectory()
        val entries = try {
            systemFileSystem.listOrNull(root.toPath()).orEmpty()
        } catch (e: Exception) {
            Logger.e(tag = "ShareContentProcessor") { "Failed to list shared files: ${e.message}" }
            return
        }
        val claimed = inFlight.value
        entries.map { it.name }.filter { it !in claimed }.forEach { safeDeleteRecursively(root, it) }
    }

    /**
     * Write a shared content descriptor (used by Android share activity or iOS extension).
     */
    fun writeContent(descriptor: SharedContentDescriptor) {
        try {
            val encoded = json.encodeToString(SharedContentDescriptor.serializer(), descriptor)
            cacheStorage.writeSharedContent(encoded)
        } catch (e: Exception) {
            Logger.e(tag = "ShareContentProcessor") { "Failed to write shared content: ${e.message}" }
        }
    }
}
