package id.homebase.api.file

import id.homebase.api.util.safeFileName
import io.ktor.client.request.forms.InputProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * A read's path is a plain file path on every platform. Some reads also take what a platform's pickers hand out:
 * - Android: every read, a `content://` URI.
 * - iOS: every read, a `file://` URL; the whole-file reads ([readFileBytes], [readFileHeaderBytes], [readFileAsFlow],
 *   [openFileInput], [sourceExists]), a Photos asset (`ph://` or its local identifier).
 * - Web: [openRanges], [readFileRange] and [getFileSize], a picked file's `blob:` URL.
 * Writes, moves and deletes take plain paths; Android's [writeStream] and [overwrite] also take a `content://` URI.
 */
interface FileOperationsProvider {
    fun openFileInput(path: String): InputProvider
    suspend fun readFileBytes(path: String): ByteArray

    /**
     * Read [path] as a stream of byte chunks (default 64 KB). Lets callers process large
     * files (video encryption, hash, upload) without allocating the full payload at once.
     *
     * The default implementation falls back to [readFileBytes] and emits a single chunk —
     * no streaming benefit, but no regression for platforms that haven't bothered to
     * override. Android and JVM provide proper streaming.
     */
    fun readFileAsFlow(path: String, chunkSize: Int = DEFAULT_HEADER_BYTES): Flow<ByteArray> = flow {
        emit(readFileBytes(path))
    }

    /**
     * Read at most [maxBytes] from the start of [path]. Designed for cheap header peeks
     * (image dimensions, MIME sniffing) where loading the full asset would waste RAM.
     *
     * The default implementation reads everything and slices — platforms with cheap
     * streaming I/O (Android, JVM) are expected to override.
     */
    suspend fun readFileHeaderBytes(path: String, maxBytes: Int = DEFAULT_HEADER_BYTES): ByteArray {
        val all = readFileBytes(path)
        return if (all.size <= maxBytes) all else all.copyOf(maxBytes)
    }

    /** Up to [length] bytes from [offset]; fewer at the end of the file. Providers that can seek override it. */
    suspend fun readFileRange(path: String, offset: Long, length: Int): ByteArray =
        readFileBytes(path).let { it.copyOfRange(minOf(offset, it.size.toLong()).toInt(), minOf(offset + length, it.size.toLong()).toInt()) }

    /**
     * [path] opened once for several [FileRanges.read]s, each with [readFileRange]'s contract, until it's closed.
     * A read then costs no open of its own, which for an Android `content://` URI is a round trip to another
     * process. Throws as [readFileRange] would for a file that can't be opened. Providers that can seek override it.
     */
    suspend fun openRanges(path: String): FileRanges = object : FileRanges {
        override suspend fun read(offset: Long, length: Int) = readFileRange(path, offset, length)
        override suspend fun size() = getFileSize(path)
    }

    /** Returns true for a missing path or a directory (neither is deleted); never throws. */
    fun deleteTempFile(path: String): Boolean
    fun getCacheDirectory(): String

    /** Size in bytes; 0 for a missing path. */
    fun getFileSize(path: String): Long

    /**
     * Whether [path] currently resolves to a readable upload source. Probed at the
     * encryption-on-send boundary so a swept/evicted temp (or a revoked
     * `content://`/`ph://` permission) fails soft — see [SourceUnavailableException]
     * — instead of throwing an uncaught read error and enqueuing a doomed outbox row.
     *
     * The default probes via [getFileSize] (size > 0 ⇒ present). Platforms whose
     * sources include URIs [getFileSize] cannot size — notably iOS `ph://` Photos
     * assets, which `getFileSize` reports as 0 — MUST override with a real existence
     * check, or every such source would be misreported as missing.
     */
    suspend fun sourceExists(path: String): Boolean = getFileSize(path) > 0L

    /**
     * Write a RAW, pre-encryption source temp into `<cacheDir>/hb-scratch/upload-temp/` (see
     * [CacheAudit.UPLOAD_TEMP_DIR_NAME]). Disposable: the CacheSweeper reaps this dir on every
     * startup / "Clear caches", so a leaked temp self-heals and can't grow — a source that's gone
     * at send time just fails soft (re-pick). Use this for the plaintext inputs to the pipeline.
     */
    suspend fun writeBytesToTempFile(
        bytes: ByteArray,
        prefix: String,
        suffix: String
    ): String

    /**
     * Absolute path of the DURABLE outbox staging directory (#842). Unlike
     * [getCacheDirectory] this location is never reclaimed by the OS under storage
     * pressure and sits outside the CacheSweeper's reach — every file here is
     * referenced by an outbox row until the send completes (long-lived when
     * offline) and is reaped ONLY along the outbox lifecycle (send success /
     * permanent drop / logout / idle orphan reap). See [OUTBOX_STAGING_DIR_NAME].
     *
     * Platform actuals: JVM app-data dir, Android `noBackupFilesDir`, iOS
     * Application Support (backup-excluded). The default — used by web — stays at
     * `<cacheDir>/outbox-temp`: the wasm FS is a RAM-only FakeFileSystem and the
     * sql.js DB is in-memory, so outbox rows don't survive a refresh either; true
     * web durability is deferred until web gets persistent storage.
     */
    fun getOutboxStagingDirectory(): String =
        getCacheDirectory().trimEnd('/') + "/" + CacheAudit.OUTBOX_TEMP_DIR_NAME

    /**
     * Reserve a unique writable path inside [getOutboxStagingDirectory] (creating
     * the dir) WITHOUT writing bytes — the seam for stream writers
     * ([writeStream] of an encrypting Flow), which must produce their output
     * directly in staging instead of writing cache scratch and copying.
     */
    suspend fun createOutboxStagingPath(prefix: String, suffix: String): String =
        createStagingPathIn(getOutboxStagingDirectory(), prefix, suffix)

    /**
     * Move an encrypted, ready-to-transmit file OR directory (e.g. an
     * `hls_<uuid>/` tree) into [getOutboxStagingDirectory] and return its new
     * absolute path. Rename-first with a recursive copy+delete fallback for
     * cross-filesystem moves — see [promoteIntoStaging].
     */
    suspend fun promoteToOutboxStaging(path: String): String =
        promoteIntoStaging(path, getOutboxStagingDirectory())

    /**
     * Write a ready-to-transmit payload (encrypted, or a public upload's plaintext) into the durable outbox
     * staging dir ([getOutboxStagingDirectory]) and return its absolute path.
     * Each staged file is referenced by an outbox row and reaped only along the
     * outbox lifecycle — never by the CacheSweeper or OS cache reclaim.
     */
    suspend fun writeBytesToOutboxTempFile(
        bytes: ByteArray,
        prefix: String,
        suffix: String
    ): String {
        val path = createOutboxStagingPath(prefix, suffix)
        writeStream(path, flowOf(bytes))
        return path
    }

    /**
     * Write [bytes] to a sequestered subdirectory `<cacheDir>/hb-scratch/share_outbound/`
     * (see [SHARE_OUTBOUND_DIR_NAME]) using a `share_<random>$suffix` filename
     * and return the absolute path. Used **only** by the chat "Share to other
     * app" flow, which decrypts a Homebase payload and hands the resulting
     * cleartext file to `Intent.ACTION_SEND` via Android `FileProvider`.
     *
     * The subdir lets [sweepShareOutbound] reap every cleartext share temp
     * as a single unit on cold start and on app foreground — bounding the
     * on-disk lifetime of decrypted Homebase content.
     */
    suspend fun writeBytesToShareOutboundFile(
        bytes: ByteArray,
        suffix: String,
    ): String

    /**
     * Reserve a unique writable path inside `<cacheDir>/hb-scratch/share_outbound/` (creating
     * the dir) WITHOUT writing bytes — the streaming seam for the "share to other
     * app" flows (#845), which decrypt a payload directly to this path via
     * `streamPayloadDecryptedToPath` instead of buffering it in RAM
     * ([writeBytesToShareOutboundFile]). Same `share_<random><suffix>` shape and
     * sequestration/sweep lifecycle: `share_outbound/` is reaped as a unit on cold
     * start and app foreground.
     */
    suspend fun createShareOutboundPath(suffix: String): String =
        createStagingPathIn(
            AppCacheDirs.scratchPath(getCacheDirectory(), SHARE_OUTBOUND_DIR_NAME),
            "share_",
            suffix,
        )

    /** A path for [name] made safe, in a folder of its own in `share_outbound/`, so whatever it's handed to sees the name. */
    suspend fun createNamedShareOutboundPath(name: String): String = "${createShareOutboundPath("")}/${safeFileName(name)}"

    /**
     * Moves the file at [from] to [to] without copying, creating [to]'s folder. False when it can't (another volume, a
     * `content://`) and when [to] already exists: a move never replaces a file.
     */
    suspend fun moveFile(from: String, to: String): Boolean = false

    /**
     * Reserve a unique writable path inside `<cacheDir>/hb-scratch/upload-temp/` (creating the
     * dir) WITHOUT writing bytes — the streaming seam for export flows that need a
     * DISPOSABLE decrypted temp (#845; e.g. vault open/share). Same dir
     * [writeBytesToTempFile] targets, so the lifecycle is unchanged: swept on every
     * startup / "Clear caches".
     */
    suspend fun createUploadTempPath(prefix: String, suffix: String): String =
        createStagingPathIn(uploadTempDirectory(), prefix, suffix)

    /** Replaces any existing file at [path], creating parent directories; an empty [data] yields a 0-byte file. */
    suspend fun writeStream(
        path: String,
        data: Flow<ByteArray>
    )

    /**
     * [writeStream] for a download the user chose to open: where the provider keeps files in memory
     * (the web) it throws [FileTooLargeForMemoryException] once [data] passes the provider's limit,
     * and removes the partial file. Elsewhere it is [writeStream].
     */
    suspend fun writeDownload(path: String, data: Flow<ByteArray>) = writeStream(path, data)

    /**
     * Writes [bytes] over the existing file at [path] from [offset], in place, leaving every other byte as it is: for a
     * size a writer only knows at the end. Throws [IllegalArgumentException], changing nothing, when the file doesn't
     * reach `offset + bytes.size`, and an I/O error when it doesn't exist. Okio's provider, which every platform's
     * extends, implements it; anything else must.
     */
    suspend fun overwrite(path: String, offset: Long, bytes: ByteArray): Unit =
        throw UnsupportedOperationException("overwrite isn't supported by ${this::class.simpleName}")

    /**
     * Resolves a path that may be a content URI (Android) or a Photos-library asset (iOS) to a real
     * filesystem path by copying it to a temp file; elsewhere returns [path] unchanged. A library photo
     * is its own resource (the full-size edit if there is one, else the original), streamed to an upload
     * temp file; a video, its movie resource. Throws [SourceUnavailableException] when the asset is gone
     * or no longer shared with the app. The copy is the caller's to delete: use [withResolvedFile].
     */
    suspend fun resolveToFilePath(path: String): String = path

    /** Whether [path] is an iOS Photos-library asset, which every read fetches whole: read it via [withResolvedFile]. */
    fun isPhotoLibraryAsset(path: String): Boolean = false

    companion object {
        const val DEFAULT_HEADER_BYTES: Int = 64 * 1024
    }
}

/** `<cacheDir>/hb-scratch/upload-temp`, for writers that can't suspend (a capture that must start synchronously). */
fun FileOperationsProvider.uploadTempDirectory(): String =
    AppCacheDirs.scratchPath(getCacheDirectory(), CacheAudit.UPLOAD_TEMP_DIR_NAME)

/**
 * Resolve [path] (which may be an Android `content://` URI) to a real
 * filesystem path, run [block] with it, and reap the resolved copy afterwards.
 *
 * [resolveToFilePath] COPIES a `content://` pick into cacheDir as
 * `resolved_*.<ext>` — a plaintext copy the full size of the source. Callers
 * that picked through the gallery (video send, vault upload) must delete that
 * copy once they've consumed it, or it lingers in cacheDir until the next
 * cold-start [CacheSweeper] run (observed: a 125 MB send leaving a 125 MB
 * `resolved_*.mp4`). This is the one shared place that pairs the resolve with
 * its delete, so no call site can forget — and on platforms where
 * `resolveToFilePath` is a no-op the path is unchanged and nothing is deleted.
 *
 * The reap runs in `finally`, so it also covers the failure path; the startup
 * sweep stays as the backstop if even that delete fails. With [resolve] false, [block]
 * gets [path] itself and nothing is copied.
 */
suspend fun <T> FileOperationsProvider.withResolvedFile(
    path: String,
    resolve: Boolean = true,
    block: suspend (resolvedPath: String) -> T,
): T {
    val resolved = if (resolve) resolveToFilePath(path) else path
    return try {
        block(resolved)
    } finally {
        if (resolved != path) deleteTempFile(resolved)
    }
}

/**
 * List form of [withResolvedFile]: resolve every path in [paths], run [block]
 * with the resolved paths (positionally aligned with [paths]), and reap each
 * resolved copy afterwards. Used by callers that pick several files at once
 * (vault multi-upload). Same reap rule per entry — a path that resolved to
 * itself (no copy made) is left alone.
 */
suspend fun <T> FileOperationsProvider.withResolvedFiles(
    paths: List<String>,
    block: suspend (resolvedPaths: List<String>) -> T,
): T {
    val resolved = mutableListOf<String>()
    try {
        for (path in paths) resolved += resolveToFilePath(path)
        return block(resolved)
    } finally {
        // Over what resolved so far, so a later path failing to resolve still reaps the earlier copies.
        resolved.forEachIndexed { i, copy -> if (copy != paths[i]) deleteTempFile(copy) }
    }
}

/** A file held open by [FileOperationsProvider.openRanges]. */
interface FileRanges : AutoCloseable {
    suspend fun read(offset: Long, length: Int): ByteArray

    /** As [FileOperationsProvider.getFileSize], with no lookup of its own; 0 where it isn't known. */
    suspend fun size(): Long

    override fun close() {}
}
