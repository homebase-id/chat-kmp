package id.homebase.api.client.drives.files

import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import co.touchlab.kermit.Logger
import id.homebase.api.client.ByteApiResponse
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.GlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.xfstQuery
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.upload.TransferUploadStatus
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.hls.HlsSegments
import io.ktor.client.HttpClient
import io.ktor.client.request.options
import io.ktor.http.Headers
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid

/** Options for payload operations with range support. */
data class PayloadOperationOptions(
    val fileSystemType: FileSystemType = FileSystemType.Standard,
    val chunkStart: Long? = null,
    val chunkLength: Long? = null,
    val lastModified: Long? = null  // TODO: <-- what is this? Cheapo versionTag check??
) {
    init {
        // A range read is uncapped, and the route reads a length of 0 as "to the end".
        require(chunkStart == null || (chunkStart >= 0 && chunkLength != null && chunkLength > 0)) { "A range needs a start and a positive length" }
    }
}

/** Response containing bytes and their content type. */
data class BytesResponse(val bytes: ByteArray, val contentType: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as BytesResponse
        if (!bytes.contentEquals(other.bytes)) return false
        if (contentType != other.contentType) return false
        return true
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + contentType.hashCode()
        return result
    }
}

@Serializable
data class DeleteLocalFilesByFileIdRequest(
    val driveId: Uuid,
    val fileIds: List<Uuid>,
    val recipients: List<OdinId>? = null,
    val hardDelete: Boolean = false,
    val fileSystemType: FileSystemType? = null,
    // Resolved when the row runs: a create stopped mid-upload has no fileId we know, and may or may not have landed.
    val uniqueIds: List<Uuid> = emptyList(),
)

@OptIn(ExperimentalEncodingApi::class)
public class DriveFileProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
    private val driveCache: DriveFileProviderCached,
    private val driveKeys: DriveKeys = ZkKeyStore,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    companion object {
        private const val TAG = "DriveFileProvider"
    }

    private val peerQuery = DriveQueryProvider(httpClient, credentialsManager, driveKeys)

    // The cache is shared; what it fetches goes out on this provider's sign-in, an app's own when it's the app's.
    private val network = DriveFileHttpProvider(httpClient, credentialsManager)

    // ==================== GET METHODS ====================

    /**
     * Gets a file header with optional decryption.
     *
     * @param driveId The target drive id containing the file
     * @param fileId The ID of the file
     * @param options Optional operation options
     * @return The HomebaseFile, or null when the identity itself says it isn't there
     */

    suspend fun getFileHeader(
        driveId: Uuid,
        fileId: Uuid
    ): HomebaseFile? {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val creds = requireCreds()
        val url = apiUrl(
            creds.domain,
            "/drives/$driveId/files/$fileId/header"
        )

        val response = encryptedGet(
            url = url,
            token = creds.accessToken,
            secret = creds.secret
        )

        if (response.status == 404 && response.fromIdentity()) {
            return null
        }

        throwForFailure(response)

        var file = deserialize<ServerFile>(response.body)
        return file.asHomebaseFile(creds.secret, keys = driveKeys)
    }

    /**
     * Gets a file header by its uniqueId.
     * Used by [DriveOutboxUploader.retryAsUpdate] to fetch the server's versionTag
     * when converting a failed UploadNewFile into an update.
     *
     * @param driveId The target drive id containing the file
     * @param uniqueId The unique ID of the file
     * @param identityNotFoundOnly Null only when the identity itself says it isn't there; a proxy's 404 throws.
     * @return The HomebaseFile or null if not found
     */
    suspend fun getFileHeaderByUid(
        driveId: Uuid,
        uniqueId: Uuid,
        identityNotFoundOnly: Boolean = false,
    ): HomebaseFile? {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(uniqueId, "uniqueId")

        val creds = requireCreds()
        val url = apiUrl(
            creds.domain,
            "/drives/$driveId/files/by-uid/$uniqueId/header"
        )

        val response = encryptedGet(
            url = url,
            token = creds.accessToken,
            secret = creds.secret
        )

        if (response.status == 404 && (!identityNotFoundOnly || response.fromIdentity())) {
            return null
        }

        throwForFailure(response)

        var file = deserialize<ServerFile>(response.body)
        return file.asHomebaseFile(creds.secret, keys = driveKeys)
    }

    /** Downloads the payload to the encrypted disk cache without decrypting it.
     *  Subsequent calls to [getPayloadBytesDecrypted] for the same key will be served from cache. */
    internal suspend fun prefetchPayload(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        onDownloadProgress: ((Float) -> Unit)? = null,
    ) {
        // A hit would read the whole entry into memory only to drop it.
        if (driveCache.isEphemeral(fileId) || driveCache.hasCachedPayload(driveId, fileId, key)) return
        driveCache.getPayloadBytesRaw(driveId, fileId, key, onDownloadProgress = onDownloadProgress, via = network)
    }

    /** Downloads a single byterange of a payload into the encrypted disk cache without decrypting.
     *  The cache is keyed by (chunkStart, chunkLength), so a later player request with the
     *  identical range will hit this entry. Used to warm the first HLS segment. */
    internal suspend fun prefetchPayloadChunk(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        chunkStart: Long,
        chunkLength: Long,
        onDownloadProgress: ((Float) -> Unit)? = null,
    ) {
        if (driveCache.isEphemeral(fileId)) return
        driveCache.getPayloadBytesRaw(
            driveId = driveId,
            fileId = fileId,
            key = key,
            options = PayloadOperationOptions(
                chunkStart = chunkStart,
                chunkLength = chunkLength,
            ),
            onDownloadProgress = onDownloadProgress,
            via = network,
        )
    }

    suspend fun markPayloadEphemeral(fileId: Uuid) = driveCache.markEphemeral(fileId)

    suspend fun evictFile(driveId: Uuid, fileId: Uuid, key: String) = driveCache.evictFile(driveId, fileId, key)

    internal suspend fun getPayloadBytesDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        onDownloadProgress: ((Float) -> Unit)? = null,
        lastModified: Long? = null,
    ): BytesResponse? {
        return driveCache.getPayloadBytesDecrypted(driveId, fileId, key, keyHeader, onDownloadProgress, lastModified, via = network)
    }

    /**
     * Fetch + decrypt a payload using the per-payload key header the server returns on the GET
     * (`SharedSecretEncryptedHeader64`) — the authoritative, race-free (key, IV) for that exact
     * served byte stream. Required for payloads whose IV the server rotates on rewrite (e.g. a
     * contact's `ext_data`), where a separately-queried `descriptor.iv` is a stale snapshot and the
     * file content IV is the wrong IV. Goes to the network because the disk cache doesn't persist
     * that header. Returns null on 404. [lastModified] versions the URL, for a browser's own cache.
     */
    internal suspend fun getPayloadBytesDecryptedViaResponseHeader(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        lastModified: Long? = null,
    ): ByteArray? {
        val raw = try {
            driveCache.getPayloadBytesRawFromNetwork(driveId, fileId, key, lastModified, via = network)
        } catch (e: NotFoundException) {
            return null
        }
        if (raw.status == 404) return null
        return decryptBytes(raw.headers, raw.bytes)
    }

    /**
     * Fetch the FULL still-encrypted bytes of a payload, going through the disk cache.
     * Returns null on 404. Used by the chat heal-redistribute path to pull an existing
     * payload (the group image) off our own drive and re-attach it to a `updateFileByUniqueId`
     * request as a `PayloadFile(isPreEncrypted=true, iv=<original iv>)` — that way peers
     * receiving the heal'd file also receive the payload bytes (the manifest would
     * otherwise be empty and the payload wouldn't ship).
     */
    internal suspend fun getPayloadBytesEncrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
    ): ByteArray? {
        val response = driveCache.getPayloadBytesRaw(driveId, fileId, key, via = network)
        if (response.status == 404) return null
        return response.bytes
    }

    /**
     * Fetch the FULL still-encrypted bytes of one of a payload's thumbnails, going
     * through the disk cache. Returns null on 404. Counterpart to
     * [getPayloadBytesEncrypted] for the heal-redistribute path: the thumbnails
     * must be re-attached alongside the payload or the `updateFileByUniqueId`
     * AppendOrOverwrite wipes them server-side (see [ResendPayloadByteSource]).
     */
    internal suspend fun getThumbBytesEncrypted(
        driveId: Uuid,
        fileId: Uuid,
        payloadKey: String,
        width: Int,
        height: Int,
        lastModified: Long?,
    ): ByteArray? {
        val response = driveCache.getThumbBytesRaw(driveId, fileId, payloadKey, width, height, lastModified, via = network)
        if (response.status == 404) return null
        return response.bytes
    }

    /**
     * Seed the payload disk cache with locally-produced bytes — exactly what the
     * server would return for this payload: its AES-CBC ciphertext, or the plain
     * bytes of a plaintext upload ([encrypted] false). Used
     * at optimistic send time so a message whose upload later fails permanently
     * still has retrievable media: [getPayloadBytesEncrypted] checks this cache
     * before the network. Counterpart write API to [getPayloadBytesEncrypted].
     */
    suspend fun cachePayloadBytes(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        bytes: ByteArray,
        contentType: String,
        encrypted: Boolean = true,
    ) = driveCache.cachePayloadBytes(driveId, fileId, key, bytes, contentType, encrypted)

    /** Thumbnail counterpart to [cachePayloadBytes]; pairs with [getThumbBytesEncrypted]. */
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
    ) = driveCache.cacheThumbBytes(driveId, fileId, payloadKey, width, height, bytes, contentType, lastModified, encrypted)

    fun removeSeededFile(driveId: Uuid, fileId: Uuid, payloads: List<PayloadDescriptor>) =
        driveCache.removeSeededFile(driveId, fileId, payloads)

    /**
     * Move a file's seeded cache entries (payloads + thumbnails) from the
     * optimistic client-minted fileId to the server-assigned one at sync-back,
     * so the sender's own media keeps hitting the cache after the local record
     * adopts the server fileId. [payloads] must be the SYNCED file's
     * descriptors (their `lastModified` becomes part of the thumb cache key).
     * Counterpart to the seed APIs above.
     */
    suspend fun rekeyCachedFile(
        driveId: Uuid,
        oldFileId: Uuid,
        newFileId: Uuid,
        payloads: List<PayloadDescriptor>,
    ) = driveCache.rekeyCachedFile(driveId, oldFileId, newFileId, payloads)

    /**
     * A range of the payload exactly as stored, still encrypted, through the chunk cache: a video segment, as a
     * player reads it by its playlist byte range. Null on 404.
     */
    internal suspend fun getPayloadChunk(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        chunkStart: Long,
        chunkLength: Long,
    ): ByteApiResponse? {
        val response = try {
            driveCache.getPayloadBytesRaw(
                driveId = driveId,
                fileId = fileId,
                key = key,
                options = PayloadOperationOptions(chunkStart = chunkStart, chunkLength = chunkLength),
                via = network,
            )
        } catch (_: NotFoundException) {
            return null
        }
        return response.takeIf { it.status != 404 }
    }

    internal suspend fun streamPayloadDecryptedToPath(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        outputPath: String,
        fileOps: FileOperationsProvider,
        onProgress: ((Float) -> Unit)? = null,
        cache: Boolean = false,
        lastModified: Long? = null,
    ): Boolean = driveCache.streamPayloadDecryptedToPath(
        driveId, fileId, key, keyHeader, outputPath, fileOps, onProgress, cache, lastModified, via = network)

    internal suspend fun streamPayloadStoredToPath(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        outputPath: String,
        fileOps: FileOperationsProvider,
        lastModified: Long?,
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean = driveCache.streamPayloadStored(driveId, fileId, key, onProgress, lastModified = lastModified, via = network) { body ->
        // A forward sends these bytes on under the file's key; a payload stored plain has none to send it under.
        check(body.encrypted) { "payload $key is stored plain" }
        fileOps.writeDownload(outputPath, body.bytes)
    }

    /** The decrypted payload to [consume] as it streams in, at any size; false when it 404s. */
    internal suspend fun streamPayloadDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        onProgress: ((Float) -> Unit)? = null,
        cache: Boolean = false,
        lastModified: Long? = null,
        segments: HlsSegments? = null,
        consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean = driveCache.streamPayloadDecrypted(driveId, fileId, key, keyHeader, onProgress, cache, lastModified, segments, network, consume)

    internal suspend fun getThumbBytesDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        payloadKey: String,
        keyHeader: KeyHeader,
        width: Int,
        height: Int,
        lastModified: Long? = null
    ): BytesResponse? {
        return driveCache.getThumbBytesDecrypted(
            driveId, fileId, payloadKey, keyHeader, width, height, lastModified, via = network,
        )
    }

    /**
     * Gets transfer history for a file (not the same as the TransferHistorySummary
     * which is sufficient for quick renders).
     *
     * @param driveId The target drive containing the file
     * @param fileId The ID of the file
     * @param fileSystemType Optional file system type
     * @return The TransferHistory or null if not found
     */
    suspend fun getTransferHistory(
        driveId: Uuid,
        fileId: Uuid
    ): TransferHistory? {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")


        val creds = requireCreds()
        val endpoint = "/drives/${driveId}/files/${fileId}/transfer-history"

        val response = encryptedGet(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            secret = creds.secret
        )

        if (response.status == 404) {
            return null
        }

        throwForFailure(response)

        return deserialize<TransferHistory>(response.body)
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
        recipients: List<OdinId>? = null,
        fileSystemType: FileSystemType? = null,
    ): DeleteFileIdBatchResult {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuidList(fileIds, "fileIds")
        val creds = requireCreds()

        val endpoint = "/drives/${driveId}/files/delete-batch/by-file-id" +
            fileSystemType.xfstQuery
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

    /**
     * Names the owner's version, read once none of our sends of the file can still land on it: a sender's delete naming
     * none is refused once anyone else changed the file. A copy deleted there, or that never landed, is done. The answer
     * says only that it was queued.
     */
    suspend fun deleteFileOverPeer(request: DeleteFileOverPeerRequest) {
        val drive = request.file.targetDrive.alias
        val copy = peerQuery.sentFileOverPeer(request.owner, drive, request.file.globalTransitId, request.fileSystemType) ?: return
        val creds = requireCreds()
        val body = PeerDeleteFileRequest(
            request.fileSystemType ?: FileSystemType.Standard, request.file, listOf(request.owner), copy.fileMetadata.versionTag,
        )
        // This route takes and answers plain JSON, not the shared-secret envelope.
        val response = plainPostJson(
            url = apiUrl(creds.domain, "/peer/${request.owner}/drives/$drive/files/senddeleterequest"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(body),
        )
        throwForFailure(response)
        val status = deserialize<Map<String, DeleteLinkedFileStatus>>(response.body)
        check(status.values.all { it == DeleteLinkedFileStatus.Enqueued }) { "delete over peer not queued: $status" }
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
        headers: Headers,
        bytes: ByteArray
    ): ByteArray {

        val payloadEncrypted =
            headers.payloadEncrypted

        val encryptedHeader64 =
            headers["sharedsecretencryptedheader64"]

        return when {
            payloadEncrypted && encryptedHeader64 != null -> {
                val encryptedKeyHeader =
                    EncryptedKeyHeader.fromBase64(encryptedHeader64)

                val keyHeader =
                    decryptKeyHeader(encryptedKeyHeader)
                        ?: error("Missing shared secret")

                decryptUsingKeyHeader(bytes, keyHeader)
            }

            payloadEncrypted ->
                error("Can't decrypt; missing keyheader")

            else ->
                bytes
        }
    }

    private suspend fun decryptUsingKeyHeader(
        encryptedBytes: ByteArray,
        keyHeader: KeyHeader
    ): ByteArray {
        return keyHeader.decrypt(encryptedBytes)
    }

}

// Request data classes for delete operations

@Serializable
data class DeleteFileRequest(val fileId: Uuid, val recipients: List<OdinId>? = null)

@Serializable
enum class DeleteLinkedFileStatus(val value: String) {
    @SerialName("enqueued")
    Enqueued("enqueued"),

    @SerialName("enqueueFailed")
    EnqueueFailed("enqueueFailed"),
}

@Serializable
data class DeleteFileResult(
    val fileId: Uuid,
    var localFileDeleted: Boolean,
    var localFileNotFound: Boolean,
    val recipientStatus: Map<String, TransferUploadStatus>? = null
)

@Serializable
data class DeleteFileIdBatchResult (
    val results: List<DeleteFileResult>
)

/** A file at the version the caller knows: a guarded write leaves it alone once it changed. */
@Serializable
data class FileVersionTag(val fileId: Uuid, val versionTag: Uuid)

fun HomebaseFile.fileVersionTag(): FileVersionTag? = fileMetadata.versionTag?.let { FileVersionTag(fileId, it) }

@Serializable
data class FileVersionTagBatch(
    val files: List<FileVersionTag>,
    val archivalStatus: ArchivalStatus? = null,
    val tombstone: TombstoneOptions? = null,
)

/** [keepUniqueId]: the tombstone keeps the file's uniqueId, so a new upload with it is refused (4105) until it's hard-deleted. */
@Serializable
data class TombstoneOptions(val keepUniqueId: Boolean)

@Serializable
data class LocalTagsBatch(val addTags: List<Uuid>, val removeTags: List<Uuid>, val files: List<LocalTagsFile>)

/** Without [localVersionTag], the change goes on top of the file's current local tags. */
@Serializable
data class LocalTagsFile(val fileId: Uuid, val localVersionTag: Uuid? = null)

/** [errorCode] is null when the write went through: the file is gone, or at the status asked for. */
@Serializable
data class PerFileResult(val fileId: Uuid, val errorCode: OdinClientErrorCode? = null)

@Serializable
data class PerFileBatchResult(val results: List<PerFileResult>)

@Serializable
data class DeleteFilesByGroupIdBatchResult(
    val results: List<DeleteFileByGroupIdResult>
)

@Serializable
data class DeleteFileByGroupIdResult(
    val groupId: Uuid,
    val deleteFileResults: List<DeleteFileResult>
)

@Serializable
data class DeleteFilesBatchRequest(val requests: List<DeleteFileRequest>)

@Serializable
data class DeleteByGroupIdRequest(
    val groupId: Uuid,
    val recipients: List<OdinId>? = null
)

@Serializable
data class DeleteByGroupIdBatchRequest(val requests: List<DeleteByGroupIdRequest>)

@Serializable
private data class PeerDeleteFileRequest(
    val fileSystemType: FileSystemType,
    val globalTransitIdFileIdentifier: GlobalTransitIdFileIdentifier,
    val recipients: List<OdinId>,
    val expectedVersionTag: Uuid?,
)

@Serializable
data class DeleteFileOverPeerRequest(
    val driveId: Uuid,
    val uniqueId: Uuid,
    val owner: OdinId,
    val file: GlobalTransitIdFileIdentifier,
    val fileSystemType: FileSystemType? = null,
    /** As [id.homebase.api.client.drives.upload.UploadFileRequest.app]. */
    val app: String? = null,
)
