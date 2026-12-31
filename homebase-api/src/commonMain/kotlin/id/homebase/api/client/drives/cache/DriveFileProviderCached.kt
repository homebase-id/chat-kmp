package id.homebase.api.client.drives.cache

import co.touchlab.kermit.Logger
import coil3.disk.DiskCache
import id.homebase.api.client.ByteApiResponse
import id.homebase.api.client.cache.CacheStats
import id.homebase.api.client.cache.clearIncludingOrphans
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.BytesResponse
import id.homebase.api.client.drives.files.StreamedBody
import id.homebase.api.client.drives.files.decryptedPayload
import id.homebase.api.client.drives.files.payloadEncrypted
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadOperationOptions
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.safeDeleteRecursively
import id.homebase.api.file.systemFileSystem
import id.homebase.api.video.hls.HlsSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import io.ktor.client.HttpClient
import io.ktor.http.Headers
import kotlin.uuid.Uuid
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath
import okio.buffer
import okio.use

internal const val THUMBNAIL_FETCH_CONCURRENCY = 30

/** A drive whose thumbnails get their own disk cache, so a large library can't push out everything else. */
data class DedicatedThumbCache(
    val driveId: Uuid,
    val maxSizeBytes: Long,
    val statsId: String,
    /** A download is cancelled once nobody waits for it: right for a grid, wrong for a contact row's avatar. */
    val cancelWhenUnwatched: Boolean = false,
) {
    companion object {
        const val DIRECTORY_NAME = "homebase-drive-thumbs-v1"
    }
}

/**
 * Disk-backed, encrypted cache for authenticated drive file bytes. Wraps
 * [DriveFileHttpProvider] so callers get transparent read-through caching
 * for payloads and thumbnails.
 *
 * Three underlying [coil3.disk.DiskCache] instances back the three
 * Storage-screen rows:
 * - `drive_payloads`   — full media payload bytes (attachments), admission-
 *   capped at PayloadSizePolicy.RENDER_LIMIT_BYTES (#845). Directory
 *   `homebase-payloads-v2`, cap 200 MB. Fetches are gated by
 *   [payloadSemaphore] (1 concurrent network request).
 * - `drive_thumbnails` — thumbnail bytes. Directory `homebase-thumbs-v2`,
 *   cap 300 MB. Fetches are gated by [thumbnailSemaphore] (30 concurrent).
 * - `hls_chunks` — HLS playback byte-range entries (#845). Directory
 *   `homebase-hls-chunks-v1`, cap 100 MB. Isolated so one long video can't
 *   evict images/attachments and vice versa; routed by request shape in
 *   [getPayloadBytesRaw].
 *
 * The payload/thumbnail split follows the same "small-hot vs large-cold"
 * stratification as PublicProfileProviderCached — thumbnails render on
 * every gallery scroll, so they are kept on their own cap where a burst
 * of full-payload fetches cannot evict them.
 *
 * Bytes are AES-CBC-encrypted on the wire and written encrypted to disk;
 * the [KeyHeader] is *not* persisted to the cache, so a copy of the cache
 * directory alone yields no plaintext.
 *
 * A separate in-memory [notFoundCache] records 404 responses so repeated
 * lookups of deleted files skip the network. Transient failures
 * (5xx, network errors) are never cached.
 *
 * Unlike [id.homebase.api.client.profile.PublicProfileProviderCached], this
 * cache has no TTL or `Cache-Control` handling: drive file bytes are
 * keyed by `(driveId, fileId, key, chunkStart, chunkLength)`, and each entry's metadata file
 * holds the [PayloadDescriptor.version] it was fetched for (blank when the writer didn't know
 * it). A read that knows the version takes any other entry as a miss and replaces it, so the
 * readers of one payload share one entry and a payload overwritten under its key is re-read.
 *
 * Both DiskCache instances are constructed eagerly. Coil's DiskCache
 * (a Kotlin port of OkHttp's DiskLruCache) is thread-safe by contract,
 * so concurrent get/put/clear are all safe and no lifecycle mutex is
 * needed. [clearCaches] calls [coil3.disk.DiskCache.clear] on each.
 */
class DriveFileProviderCached(
        httpClient: HttpClient,
        credentialsManager: CredentialsManager,
        private val fileOperationsProvider: FileOperationsProvider,
        private val dedicatedThumbCache: DedicatedThumbCache? = null,
) {
    private val delegate: DriveFileHttpProvider =
            DriveFileHttpProvider(httpClient, credentialsManager)

    private val fileSystem = systemFileSystem
    private val directory = fileOperationsProvider.getCacheDirectory()

    private val payloadSemaphore = Semaphore(1)
    private val thumbnailSemaphore = Semaphore(THUMBNAIL_FETCH_CONCURRENCY)

    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private class InFlight(val fetch: Deferred<ByteApiResponse>, val cancelWhenUnwatched: Boolean) {
        var waiters = 0
    }

    private val inFlight = HashMap<String, InFlight>()
    private val inFlightMutex = Mutex()

    // Bumped by clearCaches under inFlightMutex; a fetch only writes its result if the generation
    // it started under is still current, so a download finishing after logout cannot repopulate.
    @Volatile private var generation = 0

    // Immutable set — always replaced, never mutated in-place.
    // @Volatile ensures lock-free reads always see the latest reference.
    // Writes are serialized via notFoundCacheMutex (rare: only on 404 responses).
    // Only 404 (NotFoundException) is cached. Transient failures (5xx, network errors) are never cached.
    @Volatile private var notFoundCache: Set<String> = emptySet()
    private val notFoundCacheMutex = Mutex()

    private val payloadDir = "$directory/homebase-payloads-v2"
    private val thumbDir = "$directory/homebase-thumbs-v2"

    // Coil's DiskCache (DiskLruCache descendant) is thread-safe; no lifecycle
    // mutex, no write serialization, no construction tombstones — concurrent
    // get()/put()/clear() are all safe per the Coil contract.
    private val payloadDiskCache: DiskCache = DiskCache.Builder()
            .directory(payloadDir.toPath())
            // Use the project FileSystem abstraction: okio FileSystem.SYSTEM on native (unchanged),
            // the in-memory FakeFileSystem on web. Coil's default is FileSystem.SYSTEM, which throws
            // "Javascript does not have access to the device's file system" on wasmJs.
            .fileSystem(fileSystem)
            .maxSizeBytes(200L * 1024L * 1024L) // 200MB
            .build()

    private val thumbDiskCache: DiskCache = DiskCache.Builder()
            .directory(thumbDir.toPath())
            .fileSystem(fileSystem)
            .maxSizeBytes(300L * 1024L * 1024L) // 300MB
            .build()

    private val dedicatedThumbDiskCache: DiskCache? = dedicatedThumbCache?.let {
        DiskCache.Builder()
            .directory("$directory/${DedicatedThumbCache.DIRECTORY_NAME}".toPath())
            .fileSystem(fileSystem)
            .maxSizeBytes(it.maxSizeBytes)
            .build()
    }

    private fun dedicatedThumbFor(driveId: Uuid): DedicatedThumbCache? = dedicatedThumbCache?.takeIf { it.driveId == driveId }

    private fun thumbCacheFor(driveId: Uuid): DiskCache =
        dedicatedThumbDiskCache?.takeIf { dedicatedThumbFor(driveId) != null } ?: thumbDiskCache

    // HLS playback range-chunks get their OWN cache (#845): every byte-range a
    // player requests is an independent LRU entry, so one long video used to
    // flood the shared payload cache and evict every image/attachment — and an
    // image burst evicted warm chunks mid-playback. Isolation means the two
    // populations can no longer evict each other. Routing is by request shape
    // (chunkStart != null) inside getPayloadBytesRaw — NOT per-caller — so the
    // seg-0 preloader, ExoPlayer's decrypted-range reads, iOS LocalVideoServer's
    // encrypted-range reads, and desktop VLC range reads all converge here (all
    // four cache the same encrypted range bytes; decryption is always post-read).
    private val hlsChunkDir = "$directory/homebase-hls-chunks-v1"
    private val hlsChunkDiskCache: DiskCache = DiskCache.Builder()
            .directory(hlsChunkDir.toPath())
            .fileSystem(fileSystem)
            .maxSizeBytes(100L * 1024L * 1024L) // 100MB
            .build()

    init {
        // Fire-and-forget reclaim of the pre-migration mayakapps/kache cache
        // directories. Best-effort — a missing dir is fine, and any failure
        // here is purely a missed cleanup, not a correctness issue. Done off
        // the construction thread so an upgrade-day delete of a populated
        // 500 MB dir cannot block whatever path instantiates this class.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            safeDeleteRecursively(directory, "homebase-payloads")
            safeDeleteRecursively(directory, "homebase-thumbs")
        }
    }

    // Coil's DiskLruCache enforces `[a-z0-9_-]{1,120}` on keys. Our logical
    // cache keys (`payload:driveId:fileId:…`) contain colons and overflow that
    // length, so hash to a fixed-width hex digest. SHA-256 → 64 hex chars,
    // collision-resistant.
    private fun String.toDiskKey(): String = encodeUtf8().sha256().hex()

    // ================================================================
    // -------------------- CACHED PAYLOAD METHODS --------------------
    // ================================================================

    /**
     * Fetch raw payload bytes straight from the network, bypassing the disk cache. Use when the
     * caller needs the response headers the cache doesn't persist — notably
     * `SharedSecretEncryptedHeader64`, the authoritative per-payload key header for a payload whose
     * IV the server rotates on rewrite (e.g. a contact's `ext_data`).
     */
    internal suspend fun getPayloadBytesRawFromNetwork(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        lastModified: Long? = null,
        via: DriveFileHttpProvider = delegate,
    ): ByteApiResponse = via.getPayloadBytesRawNetwork(driveId, fileId, key, PayloadOperationOptions(lastModified = lastModified))

    // Holder counts per file; immutable map replaced under ephemeralMutex like notFoundCache.
    @Volatile private var ephemeralFiles: Map<Uuid, Int> = emptyMap()
    private val ephemeralMutex = Mutex()

    /** Reads of this file skip the disk caches until every holder has called [evictFile]; nothing is written for it. */
    suspend fun markEphemeral(fileId: Uuid) {
        ephemeralMutex.withLock { ephemeralFiles = ephemeralFiles + (fileId to (ephemeralFiles[fileId] ?: 0) + 1) }
    }

    fun isEphemeral(fileId: Uuid): Boolean = fileId in ephemeralFiles

    /**
     * Releases one [markEphemeral] hold, so a disposed viewer cannot unmark a file a live one still
     * holds, and drops whatever full-payload entry the disk cache holds for the file.
     */
    suspend fun evictFile(driveId: Uuid, fileId: Uuid, key: String) {
        ephemeralMutex.withLock {
            val holders = ephemeralFiles[fileId] ?: 0
            ephemeralFiles = if (holders <= 1) ephemeralFiles - fileId else ephemeralFiles + (fileId to holders - 1)
        }
        try {
            removeCachedPayload(driveId, fileId, key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "DriveFileProviderCached", throwable = e) { "evictFile failed for $fileId" }
        }
    }

    suspend fun getPayloadBytesRaw(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            options: PayloadOperationOptions = PayloadOperationOptions(),
            onDownloadProgress: ((Float) -> Unit)? = null,
            via: DriveFileHttpProvider = delegate,
    ): ByteApiResponse {
        if (fileId in ephemeralFiles) {
            return via.getPayloadBytesRawNetwork(driveId, fileId, key, options, onDownloadProgress)
        }
        val cacheKey = buildPayloadCacheKey(driveId, fileId, key, options.chunkStart, options.chunkLength)
        // The ONE routing decision (#845): range-shaped requests live in the
        // dedicated chunk cache, full-payload reads in the payload LRU. Keeping
        // it here (not per-caller) guarantees prefetch and playback share a
        // cache — split caches would make every seg-0 prefetch a guaranteed
        // playback miss AND pollute the payload LRU.
        val cache = if (options.chunkStart != null) hlsChunkDiskCache else payloadDiskCache
        return readThrough(cache, cacheKey, payloadSemaphore, "PayloadIO", version = options.lastModified) {
            via.getPayloadBytesRawNetwork(driveId, fileId, key, options, onDownloadProgress)
        }
    }

    internal suspend fun getPayloadBytesDecrypted(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            keyHeader: KeyHeader,
            onDownloadProgress: ((Float) -> Unit)? = null,
            lastModified: Long? = null,
            via: DriveFileHttpProvider = delegate,
    ): BytesResponse? {
        val raw =
                getPayloadBytesRaw(
                        driveId = driveId,
                        fileId = fileId,
                        key = key,
                        options = PayloadOperationOptions(lastModified = lastModified),
                        onDownloadProgress = onDownloadProgress,
                        via = via,
                )

        if (raw.status == 404) throw NotFoundException()

        return BytesResponse(bytes = delegate.decryptBytes(keyHeader, raw.headers, raw.bytes), contentType = raw.contentType)
    }

    internal suspend fun streamPayloadDecryptedToPath(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            keyHeader: KeyHeader,
            outputPath: String,
            fileOps: FileOperationsProvider = fileOperationsProvider,
            onProgress: ((Float) -> Unit)? = null,
            cache: Boolean = false,
            lastModified: Long? = null,
            via: DriveFileHttpProvider = delegate,
    ): Boolean = streamPayloadDecrypted(driveId, fileId, key, keyHeader, onProgress, cache, lastModified, via = via) { fileOps.writeDownload(outputPath, it) }

    /** Whether the payload cache holds an entry for the payload whose header reads; one that doesn't is left to readThrough, which refetches it. */
    fun hasCachedPayload(driveId: Uuid, fileId: Uuid, key: String): Boolean {
        val snapshot = payloadDiskCache.openSnapshot(buildPayloadCacheKey(driveId, fileId, key, null, null).toDiskKey()) ?: return false
        return snapshot.use { snap ->
            runCatching {
                fileSystem.read(snap.data) {
                    val ok = readInt() in 200..299
                    skip(readInt().toLong())
                    readByte()
                    ok
                }
            }.getOrDefault(false)
        }
    }

    /**
     * The decrypted payload to [consume], from the disk cache when it holds it; false when it 404s. On a miss, [cache]
     * also keeps it in the payload cache for the next read, written as it streams, never held in memory.
     */
    internal suspend fun streamPayloadDecrypted(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            keyHeader: KeyHeader,
            onProgress: ((Float) -> Unit)? = null,
            cache: Boolean = false,
            lastModified: Long? = null,
            segments: HlsSegments? = null,
            via: DriveFileHttpProvider = delegate,
            consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean = streamPayloadStored(driveId, fileId, key, onProgress, cache, lastModified, via = via) { body ->
        consume(body.bytes.decryptedPayload(body.encrypted, keyHeader, segments))
    }

    /** The payload as stored, still encrypted, to [consume]: from the disk cache when it holds it; false when it 404s. [cache] as above. */
    internal suspend fun streamPayloadStored(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            onProgress: ((Float) -> Unit)? = null,
            cache: Boolean = false,
            lastModified: Long? = null,
            via: DriveFileHttpProvider = delegate,
            consume: suspend (StreamedBody) -> Unit,
    ): Boolean {
        if (fileId in ephemeralFiles) return via.streamPayloadBody(driveId, fileId, key, onProgress, lastModified, consume)
        val cacheKey = buildPayloadCacheKey(driveId, fileId, key, null, null)
        val snapshot = payloadDiskCache.openSnapshot(cacheKey.toDiskKey())?.takeIfHolds(lastModified)
                ?: return if (cache) {
                    streamIntoCache(driveId, fileId, key, cacheKey, onProgress, lastModified, via, consume)
                } else {
                    via.streamPayloadBody(driveId, fileId, key, onProgress, lastModified, consume)
                }

        return snapshot.use { snap ->
            // A plaintext file (a public post) is cached as the server serves it, with its flag.
            val (contentType, encrypted) = fileSystem.read(snap.data) {
                readInt()
                readUtf8(readInt().toLong()) to (readByte() == 1.toByte())
            }
            val cachedFlow = channelFlow<ByteArray> {
                val channel = this
                fileSystem.read(snap.data) {
                    readInt() // skip status
                    val ctLen = readInt()
                    readUtf8(ctLen.toLong()) // skip contentType
                    readByte() // skip payloadEncrypted flag
                    val chunkSize = 65_536L
                    while (true) {
                        if (!request(chunkSize)) {
                            if (!exhausted()) channel.send(readByteArray())
                            break
                        }
                        channel.send(readByteArray(chunkSize))
                    }
                }
            }

            consume(StreamedBody(contentType, null, encrypted, cachedFlow))
            // Cache hit is local-disk speed — progress jumps straight to done.
            onProgress?.invoke(1f)
            true
        }
    }

    // Tees the encrypted body into an entry in readThrough's format, committed only once the whole body has arrived
    // under the generation it started in. A failed write only costs the entry, never the read.
    private suspend fun streamIntoCache(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            cacheKey: String,
            onProgress: ((Float) -> Unit)?,
            lastModified: Long?,
            via: DriveFileHttpProvider = delegate,
            consume: suspend (StreamedBody) -> Unit,
    ): Boolean {
        val startedGeneration = generation
        return via.streamPayloadBody(driveId, fileId, key, onProgress, lastModified) { body ->
            val size = body.contentLength
            // Without a stated size a body cut short can't be told from a whole one.
            val editor = if (size != null && size in 1..PayloadSizePolicy.RENDER_LIMIT_BYTES) {
                payloadDiskCache.openEditor(cacheKey.toDiskKey())
            } else {
                null
            }
            val sink = editor?.let { e ->
                runCatching { fileSystem.sink(e.data).buffer() }.getOrNull()?.takeIf { out ->
                    runCatching { e.stamp(lastModified); out.writeEntryHeader(200, body.contentType, body.encrypted) }
                            .onFailure { runCatching { out.close() } }
                            .isSuccess
                } ?: run {
                    e.abortQuietly()
                    null
                }
            }
            if (editor == null || sink == null) return@streamPayloadBody consume(body)

            var written = 0L
            var ok = true
            val teed = body.bytes.onEach { chunk ->
                if (!ok) return@onEach
                written += chunk.size
                ok = written <= PayloadSizePolicy.RENDER_LIMIT_BYTES && runCatching { sink.write(chunk) }.isSuccess
            }
            try {
                consume(body.copy(bytes = teed))
            } catch (e: Throwable) {
                ok = false
                throw e
            } finally {
                ok = runCatching { sink.close() }.isSuccess && ok
                if (ok && written == size) {
                    commitUnlessCleared(payloadDiskCache, editor, cacheKey, startedGeneration, "PayloadIO")
                } else {
                    editor.abortQuietly()
                    Logger.d(tag = "PayloadIO") { "cache-write SKIPPED ($written of ${size ?: "?"} bytes) key=$cacheKey" }
                }
            }
        }
    }

    // ==============================================================
    // -------------------- CACHED THUMB METHODS --------------------
    // ==============================================================

    suspend fun getThumbBytesRaw(
            driveId: Uuid,
            fileId: Uuid,
            payloadKey: String,
            width: Int,
            height: Int,
            lastModified: Long? = null,
            via: DriveFileHttpProvider = delegate,
    ): ByteApiResponse {
        val cacheKey = buildThumbCacheKey(driveId, fileId, payloadKey, width, height, lastModified)
        val cancelWhenUnwatched = dedicatedThumbFor(driveId)?.cancelWhenUnwatched == true
        return readThrough(thumbCacheFor(driveId), cacheKey, thumbnailSemaphore, "ThumbIO", cancelWhenUnwatched) {
            via.getThumbBytesRawNetwork(driveId, fileId, payloadKey, width, height, lastModified)
        }
    }

    /**
     * Read from a disk cache. Returns null on cache miss OR when the cached file
     * cannot be parsed (corrupted entry, truncated write, etc.). All exceptions are
     * logged as errors so the caller can fall through to the network cleanly.
     */
    private fun readCachedOrLog(
            cache: DiskCache,
            cacheKey: String,
            logTag: String,
            version: Long? = null,
    ): ByteApiResponse? {
        return try {
            cache.openSnapshot(cacheKey.toDiskKey())?.takeIfHolds(version)?.use { snap ->
                readBytesResponse(snap.data.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(tag = logTag, throwable = e) { "cache-read FAILED key=$cacheKey" }
            null
        }
    }

    internal var beforeCacheWrite: (() -> Unit)? = null

    internal suspend fun inFlightCount(): Int = inFlightMutex.withLock { inFlight.size }

    // One in-flight fetch per cache key, run on fetchScope so a cancelled caller only abandons its
    // await, unless [cancelWhenUnwatched] and it was the last one waiting. The same fetch also owns
    // the cache write, gated by the generation it started under.
    private suspend fun readThrough(
            cache: DiskCache,
            cacheKey: String,
            semaphore: Semaphore,
            logTag: String,
            cancelWhenUnwatched: Boolean = false,
            version: Long? = null,
            fetch: suspend () -> ByteApiResponse
    ): ByteApiResponse {
        while (true) {
            if (versionedKey(cacheKey, version) in notFoundCache) return ByteApiResponse.EMPTY_404
            readCachedOrLog(cache, cacheKey, logTag, version)?.let { return it }

            val flightKey = versionedKey(cacheKey, version)
            val startedGeneration: Int
            val entry = inFlightMutex.withLock {
                startedGeneration = generation
                val entry = inFlight[flightKey] ?: InFlight(
                    fetchScope.async(start = CoroutineStart.LAZY) {
                        fetchAndStore(cache, cacheKey, semaphore, logTag, startedGeneration, version, fetch)
                    },
                    cancelWhenUnwatched,
                ).also { inFlight[flightKey] = it }
                entry.waiters++
                entry
            }
            entry.fetch.start()
            try {
                return entry.fetch.await()
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive || generation == startedGeneration) throw e
            } finally {
                withContext(NonCancellable) { leave(flightKey, entry) }
            }
        }
    }

    // A fetch or a 404 for one version of a payload says nothing about another under the same key.
    private fun versionedKey(cacheKey: String, version: Long?) = version?.let { "$cacheKey@$it" } ?: cacheKey

    private suspend fun forgetNotFound(cacheKey: String) {
        fun marks(it: String) = it == cacheKey || it.startsWith("$cacheKey@")
        if (notFoundCache.none(::marks)) return
        notFoundCacheMutex.withLock { notFoundCache = notFoundCache.filterNot(::marks).toSet() }
    }

    private suspend fun leave(flightKey: String, entry: InFlight) = inFlightMutex.withLock {
        entry.waiters--
        if (entry.waiters == 0 && entry.cancelWhenUnwatched && !entry.fetch.isCompleted) {
            entry.fetch.cancel()
            if (inFlight[flightKey] === entry) inFlight.remove(flightKey)
        }
    }

    private suspend fun fetchAndStore(
            cache: DiskCache,
            cacheKey: String,
            semaphore: Semaphore,
            logTag: String,
            startedGeneration: Int,
            version: Long?,
            fetch: suspend () -> ByteApiResponse
    ): ByteApiResponse {
        val self = currentCoroutineContext()[Job]
        val flightKey = versionedKey(cacheKey, version)
        try {
            if (flightKey in notFoundCache) return ByteApiResponse.EMPTY_404
            readCachedOrLog(cache, cacheKey, logTag, version)?.let { return it }

            return semaphore.withPermit {
                try {
                    val result = fetch()
                    check(result.status in 200..299) {
                        "Unexpected non-2xx status ${result.status} reached disk cache write — not caching"
                    }
                    if (generation == startedGeneration) {
                        beforeCacheWrite?.invoke()
                        // A newer version fetched alongside this one may already be kept.
                        if (version == null || !cache.holdsAtLeast(cacheKey, version)) {
                            writeToDiskCache(cache, cacheKey, logTag, result, version)
                        }
                        removeIfCleared(cache, cacheKey, startedGeneration)
                        forgetNotFound(cacheKey)
                    }
                    result
                } catch (e: NotFoundException) {
                    if (generation == startedGeneration) {
                        notFoundCacheMutex.withLock { notFoundCache = notFoundCache + flightKey }
                        if (generation != startedGeneration) {
                            notFoundCacheMutex.withLock { notFoundCache = notFoundCache - flightKey }
                        }
                    }
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = logTag) {
                        "network-fetch FAILED (${e::class.simpleName}): ${e.message} key=$cacheKey"
                    }
                    throw e
                }
            }
        } finally {
            withContext(NonCancellable) {
                inFlightMutex.withLock { if (inFlight[flightKey]?.fetch === self) inFlight.remove(flightKey) }
            }
        }
    }

    // Entry points for reads this class cannot issue itself. A peer read lives in
    // PeerFileByGlobalTransitProvider, which injecting here would cycle, so it hands in its
    // own key and fetch instead. Cached bytes stay encrypted — callers decrypt post-read
    // with the KeyHeader from the file header, since no response headers survive a hit.
    internal suspend fun readPayloadThrough(
            cacheKey: String,
            version: Long? = null,
            fetch: suspend () -> ByteApiResponse
    ): ByteApiResponse = readThrough(payloadDiskCache, cacheKey, payloadSemaphore, "PayloadIO", version = version, fetch = fetch)

    internal suspend fun readThumbThrough(
            cacheKey: String,
            fetch: suspend () -> ByteApiResponse
    ): ByteApiResponse = readThrough(thumbDiskCache, cacheKey, thumbnailSemaphore, "ThumbIO", fetch = fetch)

    internal suspend fun readHlsChunkThrough(
            cacheKey: String,
            fetch: suspend () -> ByteApiResponse
    ): ByteApiResponse = readThrough(hlsChunkDiskCache, cacheKey, payloadSemaphore, "PayloadIO", fetch = fetch)

    internal suspend fun getThumbBytesDecrypted(
            driveId: Uuid,
            fileId: Uuid,
            payloadKey: String,
            keyHeader: KeyHeader,
            width: Int,
            height: Int,
            lastModified: Long? = null,
            via: DriveFileHttpProvider = delegate,
    ): BytesResponse? {
        val raw =
                getThumbBytesRaw(
                        driveId = driveId,
                        fileId = fileId,
                        payloadKey = payloadKey,
                        width = width,
                        height = height,
                        lastModified = lastModified,
                        via = via,
                )

        if (raw.status == 404) throw NotFoundException()

        val payloadEncryptedHeader = raw.headers["payloadencrypted"]
        val decryptedBytes = try {
            delegate.decryptBytes(keyHeader, raw.headers, raw.bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Single most likely NPE site when the cache is poisoned with a
            // non-2xx response from the pre-61ebe154 code path. Keep context
            // so the log pins the bad key.
            Logger.e(tag = "ThumbIO", throwable = e) {
                "thumb decrypt FAILED (${e::class.simpleName}): status=${raw.status} " +
                    "bytes=${raw.bytes.size} contentType=${raw.contentType} " +
                    "payloadEncrypted=$payloadEncryptedHeader drive=$driveId file=$fileId " +
                    "key=$payloadKey size=${width}x$height lastMod=$lastModified"
            }
            throw e
        }

        return BytesResponse(bytes = decryptedBytes, contentType = raw.contentType)
    }

    // =================================================
    // -------------------- FILE IO --------------------
    // =================================================

    /**
     * Write a ByteApiResponse to a Coil DiskCache entry. Surface failures
     * loudly (corrupt journal, full disk) but never propagate them to the
     * caller — a cache-write failure must not poison the fresh bytes the
     * caller already paid the network round-trip for.
     */
    private fun writeToDiskCache(
            cache: DiskCache,
            cacheKey: String,
            logTag: String,
            value: ByteApiResponse,
            version: Long? = null,
    ) {
        // Admission fence (#845): an entry above the render limit has no second
        // read in-app, and committing it would make Coil's trimToSize evict every
        // other entry and then the new entry itself — pure churn. The network
        // guard in requestBytes keeps full reads under the limit already; this is
        // defense-in-depth for locally-seeded bytes and any future caller.
        if (value.bytes.size > PayloadSizePolicy.RENDER_LIMIT_BYTES) {
            Logger.w(tag = logTag) {
                "cache-admit REFUSED size=${value.bytes.size} (> ${PayloadSizePolicy.RENDER_LIMIT_BYTES}) key=$cacheKey"
            }
            return
        }
        val editor = cache.openEditor(cacheKey.toDiskKey()) ?: return
        try {
            editor.stamp(version)
            writeBytesResponse(editor.data.toString(), value)
            editor.commit()
        } catch (e: CancellationException) {
            editor.abortQuietly()
            throw e
        } catch (e: Exception) {
            editor.abortQuietly()
            Logger.e(tag = logTag, throwable = e) { "cache-write FAILED key=$cacheKey" }
        }
    }

    // clearCaches bumps generation before clearing disk: a write landing before the clear is wiped by it, one landing
    // after is caught by this re-check.
    private fun removeIfCleared(cache: DiskCache, cacheKey: String, startedGeneration: Int) {
        if (generation != startedGeneration) cache.remove(cacheKey.toDiskKey())
    }

    private fun commitUnlessCleared(cache: DiskCache, editor: DiskCache.Editor, cacheKey: String, startedGeneration: Int, logTag: String) {
        if (generation != startedGeneration) return editor.abortQuietly()
        try {
            editor.commit()
            removeIfCleared(cache, cacheKey, startedGeneration)
        } catch (e: Exception) {
            editor.abortQuietly()
            Logger.e(tag = logTag, throwable = e) { "cache-write FAILED to commit key=$cacheKey" }
        }
    }

    // The entry format readBytesResponse and the stream's hit path read.
    private fun okio.BufferedSink.writeEntryHeader(status: Int, contentType: String, encrypted: Boolean) {
        // The readers take the length as a byte count.
        val type = contentType.encodeUtf8()
        writeInt(status)
        writeInt(type.size)
        write(type)
        writeByte(if (encrypted) 1 else 0)
    }

    private fun writeBytesResponse(filePath: String, value: ByteApiResponse): Boolean {
        val path = filePath.toPath()

        // Extract the payloadencrypted header - this is critical for decryption on cache reads
        val payloadEncrypted = value.headers.payloadEncrypted

        fileSystem.write(path) {
            writeEntryHeader(value.status, value.contentType, payloadEncrypted)
            write(value.bytes)
        }

        return true
    }

    private fun readBytesResponse(filePath: String): ByteApiResponse {
        val path = filePath.toPath()

        return fileSystem.read(path) {
            val status = readInt()
            val contentTypeLength = readInt()
            val contentType = readUtf8(contentTypeLength.toLong())
            val payloadEncrypted = readByte() == 1.toByte()
            val bytes = readByteArray()

            // Reconstruct the payloadencrypted header for decryption logic
            val headers =
                    if (payloadEncrypted) {
                        Headers.build { append("payloadencrypted", "true") }
                    } else {
                        Headers.Empty
                    }

            ByteApiResponse(status, headers, bytes, contentType)
        }
    }

    // =======================================================
    // -------------------- CACHE SEEDING --------------------
    // =======================================================

    /**
     * Seed the payload disk cache with bytes the client produced locally (at optimistic send time, before the server
     * has the file). The bytes must be exactly what the server would return for `GET payload`: AES-CBC encrypted with
     * the file's [KeyHeader], or, for a plaintext upload ([encrypted] false), the plain bytes. Clears any stale 404
     * marker for the key so a pre-send lookup can't shadow the seeded entry.
     */
    suspend fun cachePayloadBytes(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            bytes: ByteArray,
            contentType: String,
            encrypted: Boolean = true,
    ) {
        val cacheKey = buildPayloadCacheKey(driveId, fileId, key, null, null)
        seedCache(payloadDiskCache, cacheKey, "PayloadIO", bytes, contentType, encrypted)
    }

    /**
     * Thumbnail analog of [cachePayloadBytes]. `lastModified` defaults to null to line up with the read path's default
     * for files that have not synced back from the server yet.
     */
    suspend fun cacheThumbBytes(
            driveId: Uuid,
            fileId: Uuid,
            payloadKey: String,
            width: Int,
            height: Int,
            bytes: ByteArray,
            contentType: String,
            lastModified: Long? = null,
            encrypted: Boolean = true,
    ) {
        val cacheKey = buildThumbCacheKey(driveId, fileId, payloadKey, width, height, lastModified)
        seedCache(thumbCacheFor(driveId), cacheKey, "ThumbIO", bytes, contentType, encrypted)
    }

    /**
     * Removes what [cachePayloadBytes]/[cacheThumbBytes] wrote under [fileId] for [payloads], walked as [rekeyCachedFile]
     * walks them. Per entry and best-effort: one that can't be removed doesn't keep the rest.
     */
    fun removeSeededFile(driveId: Uuid, fileId: Uuid, payloads: List<PayloadDescriptor>) {
        for (descriptor in payloads) {
            runCatching { removeCachedPayload(driveId, fileId, descriptor.key) }
            for (thumb in descriptor.thumbnails.orEmpty()) {
                val w = thumb.pixelWidth ?: continue
                val h = thumb.pixelHeight ?: continue
                runCatching { thumbCacheFor(driveId).remove(buildThumbCacheKey(driveId, fileId, descriptor.key, w, h, null).toDiskKey()) }
            }
        }
    }

    private fun removeCachedPayload(driveId: Uuid, fileId: Uuid, key: String) {
        payloadDiskCache.remove(buildPayloadCacheKey(driveId, fileId, key, null, null).toDiskKey())
    }

    private suspend fun seedCache(
            cache: DiskCache,
            cacheKey: String,
            logTag: String,
            bytes: ByteArray,
            contentType: String,
            encrypted: Boolean,
    ) {
        writeToDiskCache(
                cache,
                cacheKey,
                logTag,
                ByteApiResponse(
                        status = 200,
                        // Load-bearing: decrypt-on-read consults it to know the cached bytes need AES-CBC.
                        headers = if (encrypted) Headers.build { append("payloadencrypted", "true") } else Headers.Empty,
                        bytes = bytes,
                        contentType = contentType
                )
        )
        forgetNotFound(cacheKey)
    }

    /**
     * Move a file's seeded cache entries from the client-minted optimistic
     * fileId to the server-assigned one. Counterpart to
     * [cachePayloadBytes]/[cacheThumbBytes]: at optimistic
     * send time entries are seeded under a random local fileId; when the file
     * syncs back the server has assigned a new fileId and readers key by it,
     * so without this the sender re-downloads media it just produced.
     *
     * [payloads] must be the SYNCED file's descriptors: thumbnail target keys
     * need the server's `lastModified` (the read path includes it in the thumb
     * key; seeds were written with null), and the thumbnail (w,h) list drives
     * which sizes to move.
     *
     * Per-entry best-effort — a missing source (LRU-evicted seed) or a failed
     * copy is logged and skipped; the only cost is a re-download.
     */
    suspend fun rekeyCachedFile(
            driveId: Uuid,
            oldFileId: Uuid,
            newFileId: Uuid,
            payloads: List<PayloadDescriptor>
    ) {
        // Chunk-cache entries are intentionally NOT rekeyed (#845): range entries
        // only exist for files already synced under their server fileId (the
        // sender's own playback uses the local file, and the seeder seeds full
        // payloads only) — there is nothing under the optimistic fileId to move.
        for (descriptor in payloads) {
            moveCacheEntry(
                    cache = payloadDiskCache,
                    oldKey = buildPayloadCacheKey(driveId, oldFileId, descriptor.key, null, null),
                    newKey = buildPayloadCacheKey(driveId, newFileId, descriptor.key, null, null),
                    logTag = "PayloadIO",
                    version = descriptor.version,
            )
            for (thumb in descriptor.thumbnails.orEmpty()) {
                val w = thumb.pixelWidth ?: continue
                val h = thumb.pixelHeight ?: continue
                moveCacheEntry(
                        cache = thumbCacheFor(driveId),
                        // Seeds are written with lastModified = null; the synced
                        // descriptor's lastModified is what readers use from now on.
                        oldKey = buildThumbCacheKey(driveId, oldFileId, descriptor.key, w, h, null),
                        newKey = buildThumbCacheKey(driveId, newFileId, descriptor.key, w, h, descriptor.lastModified),
                        logTag = "ThumbIO",
                )
            }
        }
    }

    /**
     * Copy one cache entry's on-disk file to a new key, then remove the old
     * entry. A byte-exact streaming file copy — the serialized entry format
     * (status, contentType, payloadencrypted flag, bytes) is preserved without
     * ever loading a potentially large payload into memory.
     */
    private suspend fun moveCacheEntry(
            cache: DiskCache,
            oldKey: String,
            newKey: String,
            logTag: String,
            version: Long? = null,
    ) {
        try {
            val copied = cache.openSnapshot(oldKey.toDiskKey())?.use { snapshot ->
                val editor = cache.openEditor(newKey.toDiskKey()) ?: return@use false
                try {
                    editor.stamp(version)
                    fileSystem.source(snapshot.data).use { source ->
                        fileSystem.sink(editor.data).buffer().use { sink ->
                            sink.writeAll(source)
                        }
                    }
                    editor.commit()
                    true
                } catch (e: Exception) {
                    editor.abortQuietly()
                    throw e
                }
            } ?: false

            if (!copied) {
                Logger.d(tag = logTag) { "cache-rekey skipped (no source entry or editor conflict) old=$oldKey" }
                return
            }
            // A racing read between the DB fileId swap and this copy may have
            // 404-cached the new key — clear it so the moved entry is visible.
            forgetNotFound(newKey)
            // The old key can never be read again (the local record now carries
            // the new fileId) — free its LRU budget instead of waiting for eviction.
            cache.remove(oldKey.toDiskKey())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = logTag, throwable = e) { "cache-rekey FAILED old=$oldKey new=$newKey" }
        }
    }

    // ====================================================
    // -------------------- CACHE KEYS --------------------
    // ====================================================

    private fun buildPayloadCacheKey(
            driveId: Uuid,
            fileId: Uuid,
            key: String,
            chunkStart: Long?,
            chunkLength: Long?,
    ): String =
        // Not "payload": older builds kept ranges widened by a block under that key, and those must age out unread.
        if (chunkStart == null) listOf("payload", driveId, fileId, key, "full", "full").joinToString(":")
        else listOf("range", driveId, fileId, key, chunkStart, chunkLength).joinToString(":")

    private fun DiskCache.Editor.stamp(version: Long?) = fileSystem.write(metadata) { writeUtf8(version?.toString().orEmpty()) }

    // Uids only grow, so an older reader takes the newer copy, the bytes the server would send it anyway.
    // A blank stamp is unknown and misses. Closes a snapshot it rejects, so the miss path can open an editor.
    private fun DiskCache.Snapshot.takeIfHolds(version: Long?): DiskCache.Snapshot? {
        if (version == null) return this
        val held = try {
            fileSystem.read(metadata) { readUtf8() }.toLongOrNull()
        } catch (e: Exception) {
            null
        }
        if (held != null && held >= version) return this
        close()
        return null
    }

    private fun DiskCache.holdsAtLeast(cacheKey: String, version: Long) =
        openSnapshot(cacheKey.toDiskKey())?.takeIfHolds(version)?.use { true } ?: false

    private fun buildThumbCacheKey(
            driveId: Uuid,
            fileId: Uuid,
            payloadKey: String,
            width: Int,
            height: Int,
            lastModified: Long?
    ): String =
            listOf("thumb", driveId, fileId, payloadKey, width, height, lastModified ?: "null")
                    .joinToString(":")

    suspend fun clearCaches() {
        inFlightMutex.withLock {
            generation++
            fetchScope.coroutineContext.cancelChildren()
            inFlight.clear()
        }
        // Coil's DiskCache.clear() is thread-safe; clearIncludingOrphans then deletes only files
        // that existed before the clear.
        try {
            payloadDiskCache.clearIncludingOrphans()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "DriveFileProviderCached", throwable = e) { "payload cache clear failed" }
        }
        try {
            thumbDiskCache.clearIncludingOrphans()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "DriveFileProviderCached", throwable = e) { "thumb cache clear failed" }
        }
        try {
            dedicatedThumbDiskCache?.clearIncludingOrphans()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "DriveFileProviderCached", throwable = e) { "dedicated thumb cache clear failed" }
        }
        try {
            hlsChunkDiskCache.clearIncludingOrphans()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "DriveFileProviderCached", throwable = e) { "hls chunk cache clear failed" }
        }

        notFoundCache = emptySet()
    }

    // Per-cache try/catch as defense-in-depth: a thrown size read on one cache
    // must not hide the other row. Returns sentinel `sizeBytes = CacheStats.UNAVAILABLE`
    // (-1L) so the UI can render a visible "Unavailable" row when one cache is
    // unhealthy.
    suspend fun getCacheStats(): List<CacheStats> = listOfNotNull(
        statsOf("drive_payloads", payloadDiskCache),
        statsOf("drive_thumbnails", thumbDiskCache),
        dedicatedThumbDiskCache?.let { statsOf(dedicatedThumbCache!!.statsId, it) },
        statsOf("hls_chunks", hlsChunkDiskCache),
    )

    private fun statsOf(id: String, cache: DiskCache): CacheStats = try {
        CacheStats(id = id, sizeBytes = cache.size, maxBytes = cache.maxSize)
    } catch (e: Throwable) {
        Logger.w(tag = "DriveFileProviderCached", throwable = e) { "$id stats unavailable" }
        CacheStats(id = id, sizeBytes = CacheStats.UNAVAILABLE, maxBytes = 0L)
    }
}

private fun DiskCache.Editor.abortQuietly() {
    try { abort() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
}
