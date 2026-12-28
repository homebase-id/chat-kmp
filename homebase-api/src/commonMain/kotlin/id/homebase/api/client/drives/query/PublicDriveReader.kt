package id.homebase.api.client.drives.query

import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/** What anyone may read on an identity's drives: asked without signing in, so that identity's server decides what is public. */
class PublicDriveReader(
    private val httpClient: HttpClient,
    private val driveQueryProvider: DriveQueryProvider,
) {
    suspend fun driveIds(owner: OdinId, type: Uuid): List<Uuid> =
        OdinSystemSerializer.deserialize<PublicDrives>(httpClient.get("${drivesUrl(owner)}?type=$type").body())
            .results.map { it.targetDrive.alias }

    suspend fun queryBatch(owner: OdinId, driveId: Uuid, request: QueryBatchRequest): QueryBatchResponse {
        val response = httpClient.post("${drivesUrl(owner)}/$driveId/files/query-batch") {
            contentType(ContentType.Application.Json)
            setBody(OdinSystemSerializer.serialize(request))
        }
        // Public files aren't encrypted, so there is no secret to open them with.
        return driveQueryProvider.mapQueryBatchResponse(response.body(), SecureByteArray(ByteArray(0)))
    }

    suspend fun payloadText(owner: OdinId, driveId: Uuid, fileId: Uuid, key: String): String =
        httpClient.get(payloadUrl(owner, driveId, fileId, key)).body()

    fun thumbUrl(owner: OdinId, driveId: Uuid, fileId: Uuid, key: String, maxEdge: Int): String =
        "${payloadUrl(owner, driveId, fileId, key)}/thumb?width=$maxEdge&height=$maxEdge"

    private fun drivesUrl(owner: OdinId) = "https://$owner/api/v2/drives"

    private fun payloadUrl(owner: OdinId, driveId: Uuid, fileId: Uuid, key: String) =
        "${drivesUrl(owner)}/$driveId/files/$fileId/payload/$key"

    private suspend fun HttpResponse.body(): String {
        check(status.isSuccess()) { "HTTP ${status.value} from ${call.request.url.host}" }
        return bodyAsText()
    }
}

@Serializable
private data class PublicDrives(val results: List<PublicDrive> = emptyList())

@Serializable
private data class PublicDrive(val targetDrive: TargetDrive)
