package id.homebase.api.client.drives.files

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.PayloadTooLargeException
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.crypto.hashedBy
import id.homebase.api.crypto.newHasher
import id.homebase.api.crypto.plaintextContentHash
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.isHlsVideo
import id.homebase.api.video.playableContentType
import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid

/**
 * Where an exported (streamed, decrypted) payload lands. Every destination is an
 * EXISTING swept location — exports add no new cleanup surface:
 *
 * - [ShareOutbound] — `<cacheDir>/share_outbound/` (cleartext handed to another
 *   app; reaped as a unit on cold start + foreground).
 * - [UploadTemp] — `<cacheDir>/upload-temp/` (disposable scratch; swept every
 *   startup / "Clear caches").
 * - [Scratch] — a prefixed file in `<cacheDir>/hb-scratch/export/` (`hbvid_res_*`-style;
 *   swept every startup).
 */
sealed interface ExportDestination {
    data class ShareOutbound(val suffix: String) : ExportDestination
    data class UploadTemp(val prefix: String, val suffix: String) : ExportDestination
    data class Scratch(val prefix: String, val suffix: String) : ExportDestination
}

private fun ExportDestination.withSuffix(suffix: String): ExportDestination = when (this) {
    is ExportDestination.ShareOutbound -> copy(suffix = suffix)
    is ExportDestination.UploadTemp -> copy(suffix = suffix)
    is ExportDestination.Scratch -> copy(suffix = suffix)
}

/**
 * The single entry point for reading downloaded payloads (#845) — the
 * download-side counterpart of `UploadService`. Callers declare INTENT instead
 * of picking a read primitive, which is what keeps the render/export boundary
 * from eroding one call site at a time (the share-to-app OOM existed in three
 * independent copies precisely because each caller hand-rolled
 * "get bytes → write file"):
 *
 * - [renderBytes] — RENDER intent: the payload will be decoded/rendered in-app.
 *   Byte-array read, LRU-cached, guarded at [PayloadSizePolicy.RENDER_LIMIT_BYTES]
 *   (a [PayloadTooLargeException] propagates to the caller's fallback).
 * - [exportToTemp] — EXPORT intent: the payload is passing through to a file
 *   destination (save, share, external player). Streamed decrypt (~64 KB working
 *   set) at ANY size; served from the payload cache when it holds the payload, written to it only when the caller
 *   asks (a preview's cache = true).
 *
 * Downloads are re-fetchable, therefore disposable: every destination is swept
 * scratch, never a durable location.
 */
class PayloadDownloadService(
    private val payloadReader: PayloadReader,
    private val fileOperationsProvider: FileOperationsProvider,
) {

    /**
     * Fetch a payload the app will render, decrypted, as bytes. Cache-admitted and
     * size-guarded; returns null on 404. Throws [PayloadTooLargeException] above
     * the render limit — callers with a file destination belong on [exportToTemp].
     */
    suspend fun renderBytes(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
    ): ByteArray? {
        val response = try {
            payloadReader.bytes(PayloadLocation.Own(driveId, fileId), key, keyHeader)
        } catch (e: NotFoundException) {
            return null
        } ?: return null
        return response.bytes
    }

    /**
     * Stream-decrypt a payload into a reserved path at [destination] and return
     * the absolute path, or null when the payload 404s. Bounded memory for any
     * payload size; reads a cached copy if there is one, and keeps one only with [cache].
     */
    suspend fun exportToTemp(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        destination: ExportDestination,
        onProgress: ((Float) -> Unit)? = null,
        cache: Boolean = false,
    ): String? = exportWith(destination) { path ->
        payloadReader.toFile(PayloadLocation.Own(driveId, fileId), key, keyHeader, path, cache, onProgress)
    }

    /**
     * [payload] exported as a file people can open, for handing to another app or player ([PayloadReader.writePlayable]); an HLS
     * video's ends in `.mp4` whatever [destination]'s suffix, and its type is [playableContentType]. Null when it
     * can't be. [cache] as for [PayloadReader.toFile].
     */
    suspend fun exportPlayable(
        driveId: Uuid,
        fileId: Uuid,
        payload: PayloadDescriptor,
        keyHeader: KeyHeader,
        destination: ExportDestination,
        cache: Boolean = false,
    ): String? = exportWith(if (payload.isHlsVideo) destination.withSuffix(".mp4") else destination) { path ->
        payloadReader.writePlayable(PayloadLocation.Own(driveId, fileId), payload, keyHeader, path, cache)
    }

    /** [exportToTemp] that checks the plaintext against [hash] as it streams; [keyHeader] is the payload's key. */
    suspend fun exportVerified(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        hash: PayloadHash,
        destination: ExportDestination,
        onProgress: ((Float) -> Unit)? = null,
    ): String? = exportWith(destination) { path ->
        streamVerified(PayloadLocation.Own(driveId, fileId), key, keyHeader, hash, onProgress) { fileOperationsProvider.writeDownload(path, it) }
    }

    /**
     * The decrypted payload at [at] (our drive, or the drive of whoever shares it) to [consume] as it streams in, checked
     * against [hash] on the way. A mismatch only shows once every byte was handed on, so whatever [consume] wrote must be
     * thrown away on [PayloadDamagedException]. False when the payload 404s.
     */
    suspend fun streamVerified(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        hash: PayloadHash,
        onProgress: ((Float) -> Unit)? = null,
        consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean {
        val algorithm = hash.knownAlgorithm ?: throw PayloadDamagedException("unknown algorithm ${hash.algorithm}")
        val expected = hash.plaintextContentHash(keyHeader)
            ?: throw PayloadDamagedException("unreadable ${hash.algorithm} hash")
        val hasher = algorithm.newHasher()
        // Per network chunk otherwise: thousands of UI updates for a large file.
        val found = payloadReader.stream(at, key, keyHeader, cache = false, onProgress?.let(::wholePercentFractions)) {
            consume(it.hashedBy(hasher))
        }
        if (!found) return false
        if (!hasher.digest().contentEquals(expected)) throw PayloadDamagedException("${hash.algorithm} mismatch")
        return true
    }

    /**
     * Our own payload exactly as stored, still encrypted under its file's key, for a forward to send on as it is;
     * null when it 404s. In outbox staging, where an upload's encrypted files wait: the outbox reaps it once sent.
     */
    suspend fun exportStored(driveId: Uuid, fileId: Uuid, key: String, onProgress: ((Float) -> Unit)? = null): String? =
        writeOrDelete(fileOperationsProvider.createOutboxStagingPath("fwd_", ".encrypted")) { path ->
            payloadReader.storedToFile(PayloadLocation.Own(driveId, fileId), key, path, onProgress)
        }

    private suspend fun exportWith(destination: ExportDestination, write: suspend (path: String) -> Boolean): String? {
        val path = when (destination) {
            is ExportDestination.ShareOutbound ->
                fileOperationsProvider.createShareOutboundPath(destination.suffix)
            is ExportDestination.UploadTemp ->
                fileOperationsProvider.createUploadTempPath(destination.prefix, destination.suffix)
            is ExportDestination.Scratch ->
                AppCacheDirs.scratchPath(fileOperationsProvider.getCacheDirectory(), AppCacheDirs.EXPORT) +
                    "/" + destination.prefix + randomToken() + destination.suffix
        }
        return writeOrDelete(path, write)
    }

    // A cancelled or failed export must not leave a partial copy behind.
    private suspend fun writeOrDelete(path: String, write: suspend (path: String) -> Boolean): String? {
        val ok = try {
            write(path)
        } catch (t: Throwable) {
            runCatching { fileOperationsProvider.deleteTempFile(path) }
            throw t
        }
        if (!ok) {
            runCatching { fileOperationsProvider.deleteTempFile(path) }
            return null
        }
        return path
    }

    private fun randomToken(): String = kotlin.random.Random.nextLong().toULong().toString(16)
}

class PayloadDamagedException(reason: String) : Exception("Payload failed its hash check: $reason")
