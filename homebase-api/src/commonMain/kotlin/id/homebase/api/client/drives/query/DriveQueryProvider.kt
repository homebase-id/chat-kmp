package id.homebase.api.client.drives.query

import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.errorCodeEnumOrUnhandled
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.client.drives.QueryBatchCollectionRequest
import id.homebase.api.client.drives.QueryBatchCollectionResponse
import id.homebase.api.client.drives.QueryBatchCollectionSection
import id.homebase.api.client.drives.QueryBatchSectionStatus
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.files.ValidationUtil
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.ExternalFileKey
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.UuidSerializer
import io.ktor.client.HttpClient
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.uuid.Uuid
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.shares.ShareRow
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.FileDecryptionException

/** Drive query provider for querying files from a drive */
class DriveQueryProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
    private val driveKeys: DriveKeys = ZkKeyStore,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    private val peerSends by lazy { PeerDriveQueryProvider(httpClient, credentialsManager) }

    /** GET /apps/feed/drives?type=channel — the Feed app's channel drives the caller can read. */
    suspend fun getChannelDrives(): List<ClientDriveData> {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "/apps/feed/drives"),
            queryString = "type=channel",
            token = creds.accessToken,
            secret = creds.secret,
        )
        throwForFailure(response)
        return deserialize(response.body)
    }

    /** Whether an app holds [appSlug]: GET /apps/{appSlug}/drives answers for any app, even one with no drives. */
    suspend fun isAppRegistered(appSlug: String): Boolean {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "/apps/$appSlug/drives"),
            token = creds.accessToken,
            secret = creds.secret,
        )
        // The expected "no" is answered here, before throwForFailure logs every 400 as an error.
        if (response.status == 400 &&
            parseProblemOrNull(response.body)?.errorCodeEnumOrUnhandled() == OdinClientErrorCode.InvalidDrive
        ) return false
        throwForFailure(response)
        return true
    }

    /**
     * Query a batch of files from a drive.
     *
     * @param ownerOdinId when null (the default) the query targets the logged-in user's own host
     *   (`creds.domain`) at `/drives/$driveId/files/query-batch`. When set, the query is brokered
     *   over peer to the drive's owning identity at
     *   `/peer/$ownerOdinId/drives/$driveId/files/query-batch` — the user's own host proxies the
     *   call server-side and returns headers re-encrypted under the caller's own shared secret, so
     *   the response decode path is identical. Mirrors the `/peer/$peer/…` broker convention already
     *   used by [id.homebase.api.client.peer.PeerDriveQueryProvider].
     */
    suspend fun queryBatch(
        driveId: Uuid,
        request: QueryBatchRequest,
        ownerOdinId: OdinId? = null,
        // Which file-system index to query. Standard by default; pass Comment to read comment files
        // (fileType 801), which the backend routes by the X-ODIN-FILE-SYSTEM-TYPE header, not the
        // request body — the FileQueryParams.fileSystemType field alone is ignored for routing.
        fileSystemType: FileSystemType? = null,
        externalFileKey: ExternalFileKey? = null,
        // Leaves out, and logs, a file locked with another key than the drive's, so it can't stop a sync.
        skipUnreadable: Boolean = false,
    ): QueryBatchResponse {

        ValidationUtil.requireValidUuid(driveId, "driveId")

        val creds = requireCreds()
        val path = if (ownerOdinId == null) {
            "/drives/$driveId/files/query-batch"
        } else {
            // Over-peer query-batch is a DRIVE-level route (no /files segment, unlike the per-file
            // peer routes /files/{fileId}/header etc.). Verified against the V2 backend: this returns
            // 403 unauthenticated (route exists) whereas /files/query-batch returns 404.
            "/peer/$ownerOdinId/drives/$driveId/query-batch"
        }
        val url = apiUrl(creds.domain, path)

        val jsonRequest = OdinSystemSerializer.serialize(request)

        val apiResponse = encryptedPostJson(
            url = url,
            token = creds.accessToken,
            jsonBody = jsonRequest,
            secret = creds.secret,
            extraHeaders = fileSystemType
                ?.let { mapOf("X-ODIN-FILE-SYSTEM-TYPE" to it.name) }
                ?: emptyMap(),
        )

        throwForFailure(apiResponse)

        return mapQueryBatchResponse(apiResponse.body, creds.secret, externalFileKey, skipUnreadable)
    }

    /**
     * [owner]'s copy of a file this app sent to their drive [driveId], read once none of its sends of [globalTransitId] wait
     * in this identity's outbox: until then a copy missing or behind may still be on its way, so that's a
     * [WaitingOnOwnPeerSend]. Null when it's deleted there or never landed.
     */
    suspend fun sentFileOverPeer(owner: OdinId, driveId: Uuid, globalTransitId: Uuid, fileSystemType: FileSystemType?): HomebaseFile? {
        val ours = peerSends.sendStatus(owner, driveId, globalTransitId, sentVersionTag = null)
        if (ours.pending) throw WaitingOnOwnPeerSend(globalTransitId, owner, ours.nextAttempt.takeUnless { ours.sending })
        val copy = queryBatch(
            driveId = driveId,
            request = QueryBatchRequest(
                queryParams = FileQueryParams(globalTransitId = listOf(globalTransitId), fileState = listOf(FileState.Active, FileState.Deleted)),
                resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 1, includeMetadataHeader = true),
            ),
            ownerOdinId = owner,
            fileSystemType = fileSystemType,
        ).searchResults.firstOrNull()
        return copy?.takeIf { it.fileState == FileState.Active }
    }

    /**
     * Run multiple named query-batch sections against one or more drives in a single round
     * trip: POST /drives/query-batch-collection. Each section is matched back to its request by
     * [QueryBatchCollectionSection.name]; a section-level fault never fails the collection, it comes
     * back with a [QueryBatchSectionStatus].
     */
    suspend fun queryBatchCollection(request: QueryBatchCollectionRequest, skipUnreadable: Boolean = false): QueryBatchCollectionResponse {
        request.queries.forEach { ValidationUtil.requireValidUuid(it.driveId, "driveId") }
        require(request.maxRecords >= 1) { "maxRecords must be at least 1" }

        val creds = requireCreds()
        val url = apiUrl(creds.domain, "/drives/query-batch-collection")

        val jsonRequest = OdinSystemSerializer.serialize(request)

        val apiResponse = encryptedPostJson(
            url = url,
            token = creds.accessToken,
            jsonBody = jsonRequest,
            secret = creds.secret
        )

        throwForFailure(apiResponse)

        val internal = deserialize<QueryBatchCollectionResponseInternalRaw>(apiResponse.body)
        val results = internal.results.map { section -> mapCollectionSection(section, creds.secret, skipUnreadable) }
        return QueryBatchCollectionResponse(results = results)
    }

    private suspend fun mapCollectionSection(
        internal: QueryBatchCollectionSectionInternalRaw,
        secret: SecureByteArray,
        skipUnreadable: Boolean,
    ): QueryBatchCollectionSection {
        // A failed section carries no rows, but its cursor still matters: a budgetExhausted section
        // echoes back the cursor we submitted, and dropping it would silently lose or replay records.
        val files =
            if (internal.invalidDrive) {
                emptyList()
            } else {
                decodeFiles(internal.searchResults, secret, externalFileKey = null, skipUnreadable)
            }

        return QueryBatchCollectionSection(
            name = internal.name,
            invalidDrive = internal.invalidDrive,
            status = internal.status,
            errorMessage = internal.errorMessage,
            errorCode = internal.errorCode,
            queryTime = internal.queryTime,
            includeMetadataHeader = internal.includeMetadataHeader,
            cursorState = internal.cursorState,
            searchResults = files,
            hasMoreRows = internal.hasMoreRows
        )
    }

    /**
     * Decode a query-batch response body into a [QueryBatchResponse], salvaging individually
     * corrupt file metadata rather than failing the whole batch. Shared by the own-host and
     * over-peer query paths — both receive headers encrypted under the caller's [secret].
     *
     * `internal` so the temporal-read path
     * ([id.homebase.api.client.peer.temporal.TemporalDriveReadProvider.temporalQueryBatch]) reuses the
     * exact same salvage-decode instead of duplicating it — its `/temporal/query-batch` response has
     * the identical [QueryBatchResponse] shape.
     */
    internal suspend fun mapQueryBatchResponse(
        body: String,
        secret: SecureByteArray,
        externalFileKey: ExternalFileKey? = null,
        skipUnreadable: Boolean = false,
    ): QueryBatchResponse {
        val internal = deserialize<QueryBatchResponseInternalRaw>(body)
        if (internal.invalidDrive) {
            return QueryBatchResponse.fromInvalidDrive(internal.name ?: "")
        }

        val files = decodeFiles(internal.searchResults, secret, externalFileKey, skipUnreadable)

        return QueryBatchResponse(
            name = internal.name,
            invalidDrive = internal.invalidDrive,
            queryTime = internal.queryTime,
            includeMetadataHeader = internal.includeMetadataHeader,
            cursorState = internal.cursorState,
            searchResults = files,
            hasMoreRows = internal.hasMoreRows
        )
    }

    private suspend fun decodeFiles(
        rows: List<JsonObject>,
        secret: SecureByteArray,
        externalFileKey: ExternalFileKey?,
        skipUnreadable: Boolean,
    ): List<HomebaseFile> {
        val skipped = mutableListOf<Pair<ServerFile, FileDecryptionException.WrongDriveKey>>()
        val files = rows.mapNotNull { row ->
            val serverFile = serverFileWithSafeMetadata(row)
            try {
                serverFile.asHomebaseFile(secret, externalFileKey, driveKeys)
            } catch (e: FileDecryptionException.Withheld) {
                // A share not yet open to this reader loses that file, not the page; the key's owner knows why.
                null
            } catch (e: FileDecryptionException.WrongDriveKey) {
                if (!skipUnreadable) throw e
                skipped += serverFile to e
                null
            }
        }
        if (skipped.isNotEmpty()) {
            val (first, e) = skipped.first()
            Logger.e(tag = "DriveQueryProvider") {
                "drive ${first.driveId}: skipped ${skipped.size} file(s) whose key header the drive key doesn't open: " +
                    skipped.take(5).joinToString { it.first.fileId.toString() } + " (${e.cause?.message})"
            }
        }
        return files
    }

    private fun serverFileWithSafeMetadata(serverFileJson: JsonObject): ServerFile {
        // First deserialize ServerFile with FileMetadata as JsonObject
        val serverFileWithRawMetadata = try {
            OdinSystemSerializer.json.decodeFromJsonElement<ServerFileWithRawMetadata>(serverFileJson)
        } catch (e: Throwable) {
            throw IllegalStateException("Failed to deserialize ServerFileWithRawMetadata: ${serverFileJson.toString().take(200)}", e)
        }
        
        // Try to deserialize FileMetadata separately, fallback to bad metadata if it fails
        val fileMetadata = try {
            OdinSystemSerializer.json.decodeFromJsonElement<FileMetadata>(serverFileWithRawMetadata.fileMetadata)
        } catch (e: Throwable) {
            createBadFileMetadata(serverFileWithRawMetadata.fileMetadata)
        }
        
        // Create proper ServerFile with deserialized FileMetadata
        return ServerFile(
            fileId = serverFileWithRawMetadata.fileId,
            driveId = serverFileWithRawMetadata.driveId,
            fileState = serverFileWithRawMetadata.fileState,
            fileSystemType = serverFileWithRawMetadata.fileSystemType,
            sharedSecretEncryptedKeyHeader = serverFileWithRawMetadata.sharedSecretEncryptedKeyHeader,
            fileMetadata = fileMetadata,
            serverMetadata = serverFileWithRawMetadata.serverMetadata ?: ServerMetadata(),
            priority = serverFileWithRawMetadata.priority,
            fileByteCount = serverFileWithRawMetadata.fileByteCount,
            shares = serverFileWithRawMetadata.shares,
        )
    }
    
    private fun createBadFileMetadata(fileMetadataJson: JsonObject): FileMetadata {
        // Try to salvage what we can from the corrupted FileMetadata
        val globalTransitId = fileMetadataJson["globalTransitId"]?.jsonPrimitive?.content?.let {
            try { Uuid.parse(it) } catch (e: Throwable) { null }
        }
        
        val created = fileMetadataJson["created"]?.jsonPrimitive?.content?.toLongOrNull()
        val updated = fileMetadataJson["updated"]?.jsonPrimitive?.content?.toLongOrNull()
        
        // Try to get uniqueId from appData
        val uniqueId = fileMetadataJson["appData"]?.jsonObject?.get("uniqueId")?.jsonPrimitive?.content?.let {
            try { Uuid.parse(it) } catch (e: Throwable) { null }
        }
        
        val badMessageContent = "Bad Message - Error: Corrupted FileMetadata"
        
        return FileMetadata(
            globalTransitId = globalTransitId,
            created = created?.let { UnixTimeUtc(it) } ?: UnixTimeUtc.ZeroTime,
            updated = updated?.let { UnixTimeUtc(it) } ?: UnixTimeUtc.ZeroTime,
            isEncrypted = false,
            appData = AppFileMetaData(
                uniqueId = uniqueId,
                content = badMessageContent,
                fileType = null,
                dataType = null
            )
        )
    }
}

@Serializable
data class ServerFileWithRawMetadata(
    @Serializable(with = UuidSerializer::class)
    val fileId: Uuid,
    val driveId: Uuid,
    val fileState: FileState,
    val fileSystemType: FileSystemType,
    val sharedSecretEncryptedKeyHeader: EncryptedKeyHeader,
    val fileMetadata: JsonObject, // This is the key difference - keep it as JsonObject
    // Over peer the broker returns serverMetadata=null (it's the owner's private server-side
    // bookkeeping; a member doesn't receive it). Nullable + default so the peer query decodes —
    // serverFileWithSafeMetadata substitutes an empty ServerMetadata() downstream.
    val serverMetadata: ServerMetadata? = null,
    val priority: Int = 0,
    val fileByteCount: Long = 0,
    val shares: List<ShareRow>? = null,
)

//@Serializable
//data class QueryBatchResponseInternal(
//    val name: String? = null,
//    val invalidDrive: Boolean = false,
//    val queryTime: UnixTimeUtc = UnixTimeUtc.ZeroTime,
//    val includeMetadataHeader: Boolean = false,
//    val cursorState: String? = null,
//    val searchResults: List<ServerFile> = emptyList(),
//    val hasMoreRows: Boolean = false
//)

@Serializable
data class QueryBatchResponseInternalRaw(
    val name: String? = null,
    val invalidDrive: Boolean = false,
    val queryTime: UnixTimeUtc = UnixTimeUtc.ZeroTime,
    val includeMetadataHeader: Boolean = false,
    val cursorState: String? = null,
    val searchResults: List<JsonObject> = emptyList(),
    val hasMoreRows: Boolean = false
)

@Serializable
data class QueryBatchCollectionSectionInternalRaw(
    val name: String? = null,
    val invalidDrive: Boolean = false,
    // Nullable so an unknown status from a newer server, or none at all from an older one, decodes
    // to null under coerceInputValues rather than throwing or masquerading as a known value.
    val status: QueryBatchSectionStatus? = null,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    val queryTime: UnixTimeUtc = UnixTimeUtc.ZeroTime,
    val includeMetadataHeader: Boolean = false,
    val cursorState: String? = null,
    val searchResults: List<JsonObject> = emptyList(),
    val hasMoreRows: Boolean = false
)

@Serializable
data class QueryBatchCollectionResponseInternalRaw(
    val results: List<QueryBatchCollectionSectionInternalRaw> = emptyList()
)

@Serializable
data class ClientDriveData(
    val targetDrive: TargetDrive,
    val name: String? = null,
    val attributes: Map<String, String>? = null,
)

/** Every page of [params] on [driveId] until [onPage] says stop; a cursor the server repeats ends it. */
suspend fun DriveQueryProvider.forEachPage(
    driveId: Uuid,
    params: FileQueryParams,
    options: QueryBatchResultOptionsRequest,
    ownerOdinId: OdinId? = null,
    externalFileKey: ExternalFileKey? = null,
    skipUnreadable: Boolean = false,
    onPage: suspend (QueryBatchResponse) -> Boolean,
) {
    var cursor: String? = null
    do {
        val page = queryBatch(
            driveId,
            QueryBatchRequest(queryParams = params, resultOptionsRequest = options.copy(cursorState = cursor)),
            ownerOdinId = ownerOdinId,
            externalFileKey = externalFileKey,
            skipUnreadable = skipUnreadable,
        )
        val more = onPage(page)
        cursor = page.cursorState?.takeIf { more && page.hasMoreRows && it != cursor }
    } while (cursor != null)
}

/** A send of [globalTransitId] to [owner] still waits in this identity's outbox, which tries it again at [nextAttempt] (ms). */
class WaitingOnOwnPeerSend(globalTransitId: Uuid, owner: OdinId, val nextAttempt: Long?) :
    IllegalStateException("a send of $globalTransitId to $owner is still waiting")
