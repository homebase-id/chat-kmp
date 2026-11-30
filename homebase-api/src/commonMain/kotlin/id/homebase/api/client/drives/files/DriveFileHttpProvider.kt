package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.ByteApiResponse
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.PayloadSizePolicy
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.payloadContentType
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.AesCbc
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import id.homebase.api.client.reportDownloadProgress
import io.ktor.client.request.bearerAuth
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid
import kotlin.time.Duration.Companion.minutes
import id.homebase.api.client.withIdleTimeout

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import io.ktor.utils.io.ByteReadChannel
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.availableForRead
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException

// The web engine has no socket timeout, and a download has no request timeout: only these end a stalled download.
private val DOWNLOAD_STALL = 5.minutes

// Timed on Dispatchers.Default so it counts real time, not the caller's (a test's virtual time skips ahead).
private fun ByteReadChannel.asFlow(chunkSize: Int = 64 * 1024, stallMillis: Long = DOWNLOAD_STALL.inWholeMilliseconds): Flow<ByteArray> = flow {
    val buffer = ByteArray(chunkSize)

    while (!isClosedForRead) {
        if (availableForRead == 0 && withContext(Dispatchers.Default) { withTimeoutOrNull(stallMillis) { awaitContent() } } == null) {
            throw IOException("no data for $stallMillis ms")
        }
        val read = readAvailable(buffer)
        if (read > 0) emit(buffer.copyOf(read))
    }
}

@OptIn(ExperimentalEncodingApi::class)
public class DriveFileHttpProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager
) : OdinApiProviderBase(httpClient, credentialsManager) {

    companion object {
        private const val TAG = "DriveFileHttpProvider"

        // odin-core's FileVersionTagBatchV2.MaxFiles.
        const val FILE_BATCH = 1000
    }

    // ==================== GET METHODS ====================
    /** Hands the decrypted payload to [consume] as it arrives; false when it 404s. */
    internal suspend fun streamPayloadDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        onProgress: ((Float) -> Unit)? = null,
        lastModified: Long? = null,
        consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(key.isNotBlank()) { "Key must be defined" }
        return streamDecrypted(payloadPath(driveId, fileId, key, lastModified), keyHeader, onProgress, consume)
    }

    /** The whole body at [path] to [consume], decrypted unless the server flags it plaintext; false on 404. */
    internal suspend fun streamDecrypted(
        path: String,
        keyHeader: KeyHeader,
        onProgress: ((Float) -> Unit)?,
        consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean = streamBody(path, onProgress) { body -> consume(body.decrypted(keyHeader)) }

    /** The payload as the server sends it, still encrypted, to [consume]; false when it 404s. */
    internal suspend fun streamPayloadBody(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        onProgress: ((Float) -> Unit)?,
        lastModified: Long?,
        consume: suspend (StreamedBody) -> Unit,
    ): Boolean {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(key.isNotBlank()) { "Key must be defined" }
        return streamBody(payloadPath(driveId, fileId, key, lastModified), onProgress, consume)
    }

    // The route ignores lastModified; it versions the URL, as the buffered read's query does.
    private fun payloadPath(driveId: Uuid, fileId: Uuid, key: String, lastModified: Long?): String =
        "/drives/$driveId/files/$fileId/payload/$key" + lastModified?.let { "?lastModified=$it" }.orEmpty()

    private suspend fun streamBody(
        path: String,
        onProgress: ((Float) -> Unit)?,
        consume: suspend (StreamedBody) -> Unit,
    ): Boolean {
        val creds = requireCreds()
        val url = apiUrl(creds.domain, path)

        // Streamed, not buffered: get() would read the whole body into memory, and a large file outlasts any request timeout.
        val noResponse = { IOException("no response for $DOWNLOAD_STALL") }
        return withIdleTimeout(DOWNLOAD_STALL, noResponse) { progress ->
            progress(false)
            httpClient.prepareGet(url) {
                bearerAuth(creds.accessToken)
                timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
            }.execute { response ->
                progress(true)
                if (response.status.value == 404) {
                    Logger.w(tag = TAG) { "streamDecrypted 404 url=$url" }
                    return@execute false
                }

                if (response.status.value !in 200..299) {
                    throwForFailure(
                        ByteApiResponse(
                            status = response.status.value,
                            headers = response.headers,
                            bytes = ByteArray(0),
                            contentType = "application/octet-stream"
                        )
                    )
                }

                val totalBytes = response.contentLength()
                var readSoFar = 0L
                val body =
                    response.bodyAsChannel().asFlow().let { upstream ->
                        if (onProgress == null || totalBytes == null || totalBytes <= 0L) upstream
                        else flow {
                            upstream.collect { chunk ->
                                readSoFar += chunk.size
                                onProgress((readSoFar.toFloat() / totalBytes.toFloat()).coerceAtMost(1f))
                                emit(chunk)
                            }
                        }
                    }

                // A public post's payload is plaintext with an empty keyHeader, and the server says so.
                val plaintext = response.headers["payloadencrypted"]?.equals("false", ignoreCase = true) == true
                consume(StreamedBody(payloadContentType(response.headers), totalBytes, !plaintext, body))
                onProgress?.invoke(1f)

                true
            }
        }
    }

    // This ought to be private / protected and only used by driveCache but probably rewire it all
    /**
     * Full (non-range) reads are size-guarded at [PayloadSizePolicy.RENDER_LIMIT_BYTES]
     * (#845): a payload the app can't render has no business in RAM or the LRU —
     * export flows must use [streamPayloadDecrypted]. Range reads
     * (`options.chunkStart != null`) are exempt by shape: they're the HLS playback
     * path and are bounded by their requested chunkLength.
     */
    internal suspend fun getPayloadBytesRawNetwork(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        options: PayloadOperationOptions = PayloadOperationOptions(),
        onDownloadProgress: ((Float) -> Unit)? = null,
    ): ByteApiResponse {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(key.isNotBlank()) { "Key must be defined" }

        val creds = requireCreds()

        val queryParams =
            buildMap<String, String> {
                options.lastModified?.let {
                    put("lastModified", it.toString())
                }
            }

        val rangeResult =
            DriveFileHelpers.getRangeHeader(
                options.chunkStart,
                options.chunkLength
            )

        val path =
            if (options.chunkStart != null)
                "/drives/$driveId/files/$fileId/payload/$key/${options.chunkStart}/${options.chunkLength ?: ""}"
            else
                "/drives/$driveId/files/$fileId/payload/$key"

        val url = apiUrl(creds.domain, path)

        val response = requestBytes(
            maxBytes = if (options.chunkStart == null) PayloadSizePolicy.RENDER_LIMIT_BYTES else null
        ) {
            httpClient.get(url) {
                bearerAuth(creds.accessToken)

                queryParams.forEach { (k, v) ->
                    url { parameters.append(k, v) }
                }

                rangeResult.rangeHeader?.let {
                    header(HttpHeaders.Range, it)
                }

                reportDownloadProgress(onDownloadProgress)
            }
        }

        if (response.status != 200 && response.status != 206) {
            throwForFailure(response)
        }

        return response
    }

    // TODO: I suppose we can live with this NOT being streaming, but maybe we can insert a
    // safeguard so that if it's larger than 1MB we return an error (I believe thumb max is
    // roughly 1MB)
    internal suspend fun getThumbBytesRawNetwork(
        driveId: Uuid,
        fileId: Uuid,
        payloadKey: String,
        width: Int,
        height: Int,
        lastModified: Long? = null
    ): ByteApiResponse {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(payloadKey.isNotBlank()) { "PayloadKey must be defined" }
        require(width > 0) { "Width must be positive" }
        require(height > 0) { "Height must be positive" }

        val creds = requireCreds()

        val queryParams =
            buildMap<String, String> {
                put("width", width.toString())
                put("height", height.toString())
                lastModified?.let {
                    put("lastModified", it.toString())
                }
            }


        val url =
            apiUrl(
                creds.domain,
                "/drives/$driveId/files/$fileId/payload/$payloadKey/thumb"
            )

        val response = requestBytes {
            httpClient.get(url) {
                bearerAuth(creds.accessToken)
                queryParams.forEach { (k, v) ->
                    url { parameters.append(k, v) }
                }
            }
        }

        if (response.status != 200 && response.status != 206) {
            throwForFailure(response)
        }

        return response
    }

    // ==================== DELETE METHODS ====================

    /**
     * Deletes a single file from the drive.
     *
     * @param driveId The target drive containing the file
     * @param fileId The ID of the file to delete
     * @param recipients Optional list of recipients to notify
     * @param hardDelete If true, performs a hard delete instead of soft delete
     * @return True if the file was deleted successfully
     */
    suspend fun softDeleteFile(
        driveId: Uuid,
        fileId: Uuid,
        recipients: List<OdinId>? = null
    ): DeleteFileResult {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val endpoint = "/drives/$driveId/files/$fileId/delete"

        val creds = requireCreds()

        // fileId not used  because we pass it in via query string
        val request =
            DeleteFileRequest(
                fileId = Uuid.NIL,
                recipients = recipients
            )

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(request),
            secret = creds.secret
        )

        throwForFailure(response)

        return deserialize<DeleteFileResult>(response.body)
    }

    suspend fun hardDeleteFile(
        driveId: Uuid,
        fileId: Uuid,
        recipients: List<OdinId>? = null,
    ): Boolean {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val endpoint = "/drives/$driveId/files/$fileId/hard-delete"

        val creds = requireCreds()

        // fileId not used  because we pass it in via query string
        val request =
            DeleteFileRequest(
                fileId = Uuid.NIL,
                recipients = recipients
            )

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(request),
            secret = creds.secret
        )

        throwForFailure(response)

        return response.status == 200
    }

    /** Deletes multiple files from the drive by file IDs. */
    suspend fun deleteFiles(
        driveId: Uuid,
        fileIds: List<Uuid>,
        recipients: List<OdinId>? = null
    ): DeleteFileIdBatchResult {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuidList(fileIds, "fileIds")
        val creds = requireCreds()

        val endpoint = "/drives/${driveId}/files/delete-batch/by-file-id"
        val request =
            DeleteFilesBatchRequest(
                requests =
                    fileIds.map { fileId ->
                        DeleteFileRequest(
                            fileId = fileId,
                            recipients = recipients
                        )
                    }
            )

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(request),
            secret = creds.secret
        )

        throwForFailure(response)

        return deserialize<DeleteFileIdBatchResult>(response.body)

    }

    /** Deletes [files] for good, payloads and all, leaving no tombstone: each only at its versionTag. */
    suspend fun hardDeleteFiles(driveId: Uuid, files: List<FileVersionTag>): PerFileBatchResult =
        perFileBatch(driveId, "hard-delete-batch", files.size, OdinSystemSerializer.serialize(FileVersionTagBatch(files)))

    /** Deletes [files], leaving tombstones: each only at its versionTag. */
    suspend fun softDeleteFiles(driveId: Uuid, files: List<FileVersionTag>, tombstone: TombstoneOptions? = null): PerFileBatchResult =
        perFileBatch(driveId, "soft-delete-batch", files.size, OdinSystemSerializer.serialize(FileVersionTagBatch(files, tombstone = tombstone)))

    /** Sets only the archivalStatus of [files], each only at its versionTag, leaving the rest of each header as it is. */
    suspend fun updateArchivalStatus(driveId: Uuid, status: ArchivalStatus, files: List<FileVersionTag>): PerFileBatchResult =
        perFileBatch(driveId, "update-archival-status-batch", files.size, OdinSystemSerializer.serialize(FileVersionTagBatch(files, status)))

    /**
     * Adds [add] and removes [remove] in each of [fileIds]' local tags, on top of whatever tags each holds, and a file
     * already as asked counts as done. With [localVersionTag] each file changes only at that local version ([Uuid.NIL]:
     * its local data was never written), else its answer is versionTagMismatch.
     */
    suspend fun updateLocalTags(driveId: Uuid, fileIds: List<Uuid>, add: List<Uuid>, remove: List<Uuid>, localVersionTag: Uuid? = null): PerFileBatchResult =
        perFileBatch(driveId, "update-local-tags-batch", fileIds.size, OdinSystemSerializer.serialize(LocalTagsBatch(add, remove, fileIds.map { LocalTagsFile(it, localVersionTag) })))

    /** One answer per file, in order; one file's answer never stops the others. At most [FILE_BATCH] per call. */
    private suspend fun perFileBatch(driveId: Uuid, endpoint: String, files: Int, jsonBody: String): PerFileBatchResult {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        require(files in 1..FILE_BATCH) { "1 to $FILE_BATCH files, not $files" }
        val creds = requireCreds()

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "/drives/$driveId/files/$endpoint"),
            token = creds.accessToken,
            jsonBody = jsonBody,
            secret = creds.secret
        )

        throwForFailure(response)

        return deserialize<PerFileBatchResult>(response.body)
    }

    /** Deletes files from the drive by group IDs. */
    suspend fun deleteFilesByGroupId(
        driveId: Uuid,
        groupIds: List<Uuid>,
        recipients: List<OdinId>? = null
    ): DeleteFilesByGroupIdBatchResult {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuidList(groupIds, "groupIds")

        val creds = requireCreds()

        val endpoint = "/drives/${driveId}/files/delete-batch/by-group-id"
        val request =
            DeleteByGroupIdBatchRequest(
                requests =
                    groupIds.map { groupId ->
                        DeleteByGroupIdRequest(
                            groupId = groupId,
                            recipients = recipients
                        )
                    }
            )

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(request),
            secret = creds.secret
        )

        throwForFailure(response)

        return deserialize<DeleteFilesByGroupIdBatchResult>(response.body)

    }

    // ==================== PRIVATE HELPER METHODS ====================

    /** Decrypts the key header using the shared secret. */
    private suspend fun decryptKeyHeader(encryptedKeyHeader: EncryptedKeyHeader): KeyHeader? {
        val sharedSecret = credentialsManager.getActiveCredentials()?.sharedSecret ?: return null
        return encryptedKeyHeader.decryptAesToKeyHeader(sharedSecret)
    }

    /** Decrypts JSON content from file metadata. */
    private suspend fun decryptJsonContent(metadata: FileMetadata, keyHeader: KeyHeader): String? {
        val content = metadata.appData.content ?: return null
        if (!metadata.isEncrypted) return content

        return try {
            val encryptedBytes = Base64.decode(content)
            val decryptedBytes = keyHeader.decrypt(encryptedBytes)
            decryptedBytes.decodeToString()
        } catch (e: Exception) {
            Logger.e(tag = TAG) { "[odin-kt:decryptJsonContent] ${e.message}" }
            null
        }
    }

    /**
     * Decrypts bytes using the shared secret (full payload/thumbnail decryption).
     */
    public suspend fun decryptBytes(
        keyHeader: KeyHeader,
        headers: Headers,
        bytes: ByteArray
    ): ByteArray {

        val payloadEncrypted =
            headers["payloadencrypted"]?.equals("true", ignoreCase = true) == true

//        val encryptedHeader64 =
//            headers["sharedsecretencryptedheader64"]

        return when {
            payloadEncrypted -> {
                decryptUsingKeyHeader(bytes, keyHeader)
            }

            else -> bytes
        }
    }


    /** Decrypts chunked bytes with offset handling. */
    suspend fun decryptChunkedBytes(
        headers: Headers,
        responseBytes: ByteArray,
        keyHeader: KeyHeader,
        startOffset: Int,
        chunkStart: Int
    ): ByteArray {

        val payloadEncrypted =
            headers["payloadencrypted"]?.equals("true", ignoreCase = true) == true

        if (payloadEncrypted) {

            val key = keyHeader.aesKey

            val (iv, cipher) = run {
                val padding = ByteArray(16) { 16 }

                val encryptedPadding =
                    AesCbc.encrypt(
                        padding,
                        key,
                        iv = responseBytes.copyOfRange(
                            responseBytes.size - 16,
                            responseBytes.size
                        )
                    ).copyOfRange(0, 16)

                if (chunkStart == 0) {
                    // First block
                    Pair(
                        keyHeader.iv,
                        mergeByteArrays(
                            listOf(responseBytes, encryptedPadding)
                        )
                    )
                } else {
                    // Middle blocks
                    Pair(
                        responseBytes.copyOfRange(0, 16),
                        mergeByteArrays(
                            listOf(
                                responseBytes.copyOfRange(16, responseBytes.size),
                                encryptedPadding
                            )
                        )
                    )
                }
            }

            val decryptedBytes = AesCbc.decrypt(cipher, key, iv)

            // Match TS behavior:
            // decryptedBytes.slice(startOffset ? startOffset - 16 : 0)
            val sliceStart =
                if (startOffset > 0) maxOf(startOffset - 16, 0) else 0

            return decryptedBytes.copyOfRange(sliceStart, decryptedBytes.size)

        } else {
            // Not encrypted → return raw bytes with offset
            return responseBytes.copyOfRange(startOffset, responseBytes.size)
        }
    }


    fun mergeByteArrays(chunks: List<ByteArray>): ByteArray {
        var size = 0
        for (chunk in chunks) {
            size += chunk.size
        }

        val merged = ByteArray(size)
        var offset = 0

        for (chunk in chunks) {
            chunk.copyInto(
                destination = merged,
                destinationOffset = offset
            )
            offset += chunk.size
        }

        return merged
    }

    private suspend fun decryptUsingKeyHeader(
        encryptedBytes: ByteArray,
        keyHeader: KeyHeader
    ): ByteArray {
        return keyHeader.decrypt(encryptedBytes)
    }

}

/** A payload body as it streams in: [bytes] are encrypted when [encrypted]. */
internal data class StreamedBody(val contentType: String, val contentLength: Long?, val encrypted: Boolean, val bytes: Flow<ByteArray>) {
    fun decrypted(keyHeader: KeyHeader): Flow<ByteArray> =
        if (encrypted) AesCbc.streamDecryptWithCbc(bytes, keyHeader.aesKey, keyHeader.iv) else bytes
}
