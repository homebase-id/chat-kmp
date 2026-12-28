package id.homebase.api.client.drives.query

import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/** What anyone may read on an identity's drives: asked without signing in, so that identity's server decides what is public. */
class PublicDriveReader(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
    private val driveQueryProvider: DriveQueryProvider,
) : OdinApiProviderBase(httpClient, credentialsManager) {
    suspend fun driveIds(owner: OdinId, type: Uuid): List<Uuid> =
        deserialize<PagedResult<PublicDrive>>(read { httpClient.get("${drivesUrl(owner)}?type=$type") })
            .results.map { it.targetDrive.alias }

    suspend fun queryBatch(owner: OdinId, driveId: Uuid, request: QueryBatchRequest): QueryBatchResponse {
        val body = read {
            httpClient.post("${drivesUrl(owner)}/$driveId/files/query-batch") {
                contentType(ContentType.Application.Json)
                setBody(OdinSystemSerializer.serialize(request))
            }
        }
        // Public files aren't encrypted, so there is no secret to open them with.
        return driveQueryProvider.mapQueryBatchResponse(body, SecureByteArray(ByteArray(0)))
            .also { check(!it.invalidDrive) { "$owner has no drive $driveId for everyone" } }
    }

    // Caches keep an answer by its address for a year, so an edited payload needs a new one.
    suspend fun payloadText(owner: OdinId, driveId: Uuid, fileId: Uuid, payload: PayloadDescriptor): String =
        read {
            httpClient.get("${drivesUrl(owner)}/$driveId/files/$fileId/payload/${payload.key}") { parameter("lastModified", payload.version) }
        }

    private fun drivesUrl(owner: OdinId) = apiUrl(owner, "/drives")

    private suspend fun read(call: suspend () -> HttpResponse): String =
        request(call, secret = null).also { throwForFailure(it) }.body
}

@Serializable
private data class PublicDrive(val targetDrive: TargetDrive)
