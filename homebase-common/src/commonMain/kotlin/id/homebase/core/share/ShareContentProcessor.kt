package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.api.file.safeDeleteRecursively
import id.homebase.api.file.systemFileSystem
import id.homebase.api.util.safeFileName
import id.homebase.api.util.splitExtension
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
    // A destination this build no longer has (Moments) falls back to the default, Chat.
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val claimLock = Mutex()
    // Guarded by claimLock: a share claimed before the startup sweep ran is no longer pending, yet still in use.
    private val claimedThisProcess = mutableSetOf<String>()

    // A share owns the top-level entries its names start with: its `<shareId>/` directory, or a flat file.
    private fun entriesOf(descriptor: SharedContentDescriptor): Set<String> =
        descriptor.fileNames.map { it.substringBefore('/') }.filter { it.isNotEmpty() }.toSet()

    /**
     * Read the pending descriptor and remove it in one step, so a second trigger for the
     * same share finds nothing. A descriptor [accept] refuses is left in place. The staged
     * files belong to the claimant, which calls [cleanup] once its flow is done with them.
     */
    suspend fun claimPendingContent(
        accept: (SharedContentDescriptor) -> Boolean = { true },
    ): SharedContentDescriptor? = claimLock.withLock {
        val descriptor = readPendingContent() ?: return@withLock null
        if (!accept(descriptor)) return@withLock null
        // Cleared before the move: a pending descriptor must never name files that have moved.
        cacheStorage.clearSharedContentDescriptor()
        underOriginalNames(descriptor).also { claimedThisProcess += entriesOf(it) }
    }

    // The iOS extension can't run safeFileName, so its flat staged files get their real names here.
    private fun underOriginalNames(descriptor: SharedContentDescriptor): SharedContentDescriptor {
        val root = cacheStorage.getSharedFilesDirectory().toPath()
        val fileNames = descriptor.fileNames.mapIndexed { index, staged ->
            val sent = descriptor.originalName(index)
            if (sent == null || '/' in staged) return@mapIndexed staged
            val (dir, ext) = splitExtension(staged)
            // The MIME type came from the staged extension; Photos suggests "IMG_1234", Contacts "St. John".
            val original = if (splitExtension(sent).second.equals(ext, ignoreCase = true)) sent else safeFileName(sent, extension = ext.drop(1))
            try {
                systemFileSystem.createDirectory(root / dir, mustCreate = true)
                systemFileSystem.atomicMove(root / staged, root / dir / original)
                "$dir/$original"
            } catch (e: Exception) {
                Logger.w(tag = "ShareContentProcessor") { "Keeping staged name $staged: ${e.message}" }
                staged
            }
        }
        return descriptor.copy(fileNames = fileNames)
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
        val root = cacheStorage.getSharedFilesDirectory()
        entriesOf(descriptor).forEach { safeDeleteRecursively(root, it) }
    }

    fun discardShare(shareId: String) {
        safeDeleteRecursively(cacheStorage.getSharedFilesDirectory(), shareId)
    }

    /**
     * At app start: delete the shares whose descriptor a later share replaced before anyone claimed
     * them, the only ones no claimant will clean up. Keeps the pending share, every share this process
     * claimed, and anything written since [processStartEpochMs], which a share staging now may still be copying.
     */
    suspend fun sweepUnreferencedShares(processStartEpochMs: Long) = claimLock.withLock {
        val root = cacheStorage.getSharedFilesDirectory()
        val entries = try {
            systemFileSystem.listOrNull(root.toPath()).orEmpty()
        } catch (e: Exception) {
            Logger.e(tag = "ShareContentProcessor") { "Failed to list shared files: ${e.message}" }
            return@withLock
        }
        val keep = claimedThisProcess + readPendingContent()?.let(::entriesOf).orEmpty()
        entries.map { it.name }.filter { it !in keep }
            .forEach { safeDeleteRecursively(root, it, olderThanEpochMs = processStartEpochMs) }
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
