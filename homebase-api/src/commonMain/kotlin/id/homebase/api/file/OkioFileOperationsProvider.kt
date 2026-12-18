package id.homebase.api.file

import kotlin.coroutines.CoroutineContext
import io.ktor.client.request.forms.InputProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import id.homebase.api.coroutines.ioDispatcher as defaultIoDispatcher
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import okio.FileHandle
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Source
import okio.buffer
import okio.use
import okio.Path
import okio.Path.Companion.toPath
import kotlin.random.Random

/**
 * okio-backed [FileOperationsProvider]. The [fileSystem] is injected, so the exact same logic runs
 * over any okio `FileSystem` — a real disk, the web's in-memory `FakeFileSystem`, or a test
 * `FakeFileSystem`. The web provider ([WebFileOperationsProvider]) is just this bound to the wasm
 * [systemFileSystem]; keeping the logic here (not in the wasm-only source set) lets it be unit
 * tested generically against a `FakeFileSystem` without any wasm test harness.
 */
open class OkioFileOperationsProvider(
    private val fileSystem: FileSystem,
    private val cacheDir: String,
    private val io: CoroutineDispatcher = defaultIoDispatcher,
    private val downloadLimitBytes: Long? = null,
) : FileOperationsProvider {

    /** The file a read's [path] names; iOS also takes a `file://` URL. */
    protected open fun pathOf(path: String): Path = path.toPath()

    protected open fun openSource(path: String): Source = fileSystem.source(pathOf(path))

    /**
     * Lazy, CHUNKED multipart upload source (#947). Previously this read the whole
     * file eagerly at `openFileInput` time and replayed the captured array on every
     * block invocation. Now each ktor block invocation reopens the file (the block
     * is re-invoked on ktor retries and outbox re-drives) and streams 64 KB at a
     * time. `size` stays populated from metadata — it feeds the multipart
     * Content-Length and is pinned by OkioFileOperationsProviderTest.
     */
    override fun openFileInput(path: String): InputProvider =
        InputProvider(size = fileSystem.metadataOrNull(pathOf(path))?.size) {
            OkioBackedRawSource(openSource(path).buffer()).buffered()
        }

    override suspend fun readFileBytes(path: String): ByteArray = withContext(io) {
        openSource(path).buffer().use { it.readByteArray() }
    }

    override suspend fun readFileRange(path: String, offset: Long, length: Int): ByteArray =
        openRanges(path).use { it.read(offset, length) }

    override suspend fun openRanges(path: String): FileRanges {
        val handle = openClosingOnCancel(io, FileHandle::close) { fileSystem.openReadOnly(pathOf(path)) }
        return object : FileRanges {
            override suspend fun read(offset: Long, length: Int) = withContext(io) { handle.readUpTo(offset, length) }
            override suspend fun size() = withContext(io) { handle.size() }
            override fun close() = handle.close()
        }
    }

    private fun FileHandle.readUpTo(offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var filled = 0
        while (filled < length) {
            val n = read(offset + filled, out, filled, length - filled)
            if (n <= 0) break
            filled += n
        }
        return out.copyOf(filled)
    }

    override suspend fun readFileHeaderBytes(path: String, maxBytes: Int): ByteArray = withContext(io) {
        openSource(path).buffer().use { source ->
            source.request(maxBytes.toLong())
            source.readByteArray(minOf(source.buffer.size, maxBytes.toLong()))
        }
    }

    // Real chunked streaming (#842) — the interface default emits the whole file as
    // ONE chunk, defeating streamed encryption's bounded-memory point.
    override fun readFileAsFlow(path: String, chunkSize: Int): Flow<ByteArray> = flow {
        openSource(path).buffer().use { source ->
            // Okio's read returns at most one 8 KB segment: fill the chunk, or each emit carries 8 KB.
            while (true) {
                val buf = ByteArray(chunkSize)
                var filled = 0
                while (filled < chunkSize) {
                    val read = source.read(buf, filled, chunkSize - filled)
                    if (read == -1) break
                    filled += read
                }
                if (filled > 0) emit(if (filled == chunkSize) buf else buf.copyOf(filled))
                if (filled < chunkSize) break
            }
        }
    }.flowOn(io)

    override fun deleteTempFile(path: String): Boolean {
        val p = path.toPath()
        val meta = fileSystem.metadataOrNull(p) ?: return true
        if (meta.isDirectory) return true
        return runCatching { fileSystem.delete(p); true }.getOrDefault(false)
    }

    override fun getCacheDirectory(): String = cacheDir

    override fun getFileSize(path: String): Long =
        fileSystem.metadataOrNull(pathOf(path))?.size ?: 0L

    override suspend fun sourceExists(path: String): Boolean = withContext(io) {
        fileSystem.exists(pathOf(path))
    }

    override suspend fun writeBytesToTempFile(
        bytes: ByteArray,
        prefix: String,
        suffix: String
    ): String {
        return writeBytesIn(CacheAudit.UPLOAD_TEMP_DIR_NAME, bytes, prefix, suffix)
    }

    // Staging location keeps the interface default (<cacheDir>/outbox-temp — on web the whole
    // FS is a RAM FakeFileSystem, so true durability is deferred; see the interface KDoc), but
    // the path/promote operations must run over the INJECTED fileSystem, not the global
    // systemFileSystem the interface defaults use — otherwise web/test writes would land on the
    // wrong filesystem.
    override suspend fun createOutboxStagingPath(prefix: String, suffix: String): String = withContext(io) {
        createStagingPathIn(getOutboxStagingDirectory(), prefix, suffix, fileSystem)
    }

    override suspend fun promoteToOutboxStaging(path: String): String =
        promoteIntoStaging(path, getOutboxStagingDirectory(), fileSystem)

    override suspend fun createShareOutboundPath(suffix: String): String = withContext(io) {
        createStagingPathIn(AppCacheDirs.scratchPath(getCacheDirectory(), SHARE_OUTBOUND_DIR_NAME), "share_", suffix, fileSystem)
    }

    override suspend fun createUploadTempPath(prefix: String, suffix: String): String = withContext(io) {
        createStagingPathIn(AppCacheDirs.scratchPath(getCacheDirectory(), CacheAudit.UPLOAD_TEMP_DIR_NAME), prefix, suffix, fileSystem)
    }

    // upload-temp is swept every startup (disposable).
    private suspend fun writeBytesIn(dirName: String, bytes: ByteArray, prefix: String, suffix: String): String =
        withContext(io) {
            val dir = AppCacheDirs.scratchPath(getCacheDirectory(), dirName).toPath()
            fileSystem.createDirectories(dir)
            val path = dir / "$prefix${randomToken()}$suffix"
            fileSystem.write(path) { write(bytes) }
            path.toString()
        }

    override suspend fun writeBytesToShareOutboundFile(
        bytes: ByteArray,
        suffix: String,
    ): String = writeBytesIn(SHARE_OUTBOUND_DIR_NAME, bytes, "share_", suffix)

    override suspend fun moveFile(from: String, to: String): Boolean = withContext(io) {
        try {
            // atomicMove replaces an existing target on every platform
            if (fileSystem.exists(to.toPath())) return@withContext false
            to.toPath().parent?.let { fileSystem.createDirectories(it) }
            fileSystem.atomicMove(from.toPath(), to.toPath())
            true
        } catch (e: IOException) {
            false
        }
    }

    override suspend fun writeStream(
        path: String,
        data: Flow<ByteArray>
    ) = withContext(io) {
        val p = path.toPath()
        p.parent?.let { fileSystem.createDirectories(it) }
        // okio's write{} block is non-suspend, so stream into a buffered sink instead.
        fileSystem.sink(p).buffer().use { sink ->
            data.collect { chunk -> sink.write(chunk) }
        }
    }

    override suspend fun overwrite(path: String, offset: Long, bytes: ByteArray) = withContext(io) {
        fileSystem.openReadWrite(path.toPath(), mustCreate = false, mustExist = true).use { handle ->
            require(offset >= 0 && offset + bytes.size <= handle.size()) { "overwrite past the end of $path" }
            handle.write(offset, bytes, 0, bytes.size)
        }
    }

    override suspend fun writeDownload(path: String, data: Flow<ByteArray>) {
        val limit = downloadLimitBytes ?: return writeStream(path, data)
        withContext(io) {
            val p = path.toPath()
            p.parent?.let { fileSystem.createDirectories(it) }
            try {
                fileSystem.sink(p).buffer().use { sink ->
                    var written = 0L
                    data.collect { chunk ->
                        written += chunk.size
                        if (written > limit) throw FileTooLargeForMemoryException(limit)
                        sink.write(chunk)
                    }
                }
            } catch (e: Throwable) {
                runCatching { fileSystem.delete(p) }
                throw e
            }
        }
    }

    private fun randomToken(): String = Random.nextLong().toULong().toString(16)
}

/**
 * A [kotlinx.io.RawSource] over an okio [BufferedSource], read in [chunkSize] steps —
 * the lazy backing for [OkioFileOperationsProvider.openFileInput] (#947). Holds at
 * most one chunk in memory. No okio↔kotlinx-io bridge exists in the repo; this small
 * adapter is that bridge for the read direction.
 */
private class OkioBackedRawSource(
    private val source: BufferedSource,
    private val chunkSize: Int = FileOperationsProvider.DEFAULT_HEADER_BYTES,
) : RawSource {
    private val buf = ByteArray(chunkSize)

    override fun readAtMostTo(sink: Buffer, byteCount: Long): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative: $byteCount" }
        if (byteCount == 0L) return 0L
        val read = source.read(buf, 0, minOf(byteCount, chunkSize.toLong()).toInt())
        if (read == -1) return -1L
        sink.write(buf, startIndex = 0, endIndex = read)
        return read.toLong()
    }

    override fun close() = source.close()
}

/**
 * [open] run in [context], its result closed with [close] when the caller is cancelled as it returns: withContext hands
 * a result back to a cancelled caller in a cancellable way, dropping it.
 */
internal suspend fun <T : Any> openClosingOnCancel(context: CoroutineContext, close: (T) -> Unit, open: () -> T): T {
    var opened: T? = null
    try {
        withContext(context) { opened = open() }
    } catch (t: Throwable) {
        opened?.let { runCatching { close(it) } }
        throw t
    }
    return checkNotNull(opened)
}
