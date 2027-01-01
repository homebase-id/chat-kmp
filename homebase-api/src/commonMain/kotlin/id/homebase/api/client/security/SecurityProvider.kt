package id.homebase.api.client.security

import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.UuidSerializer
import io.ktor.client.HttpClient
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** The security and DNS routes the server opens to the Chat app's token, and to no other app's. */
class SecurityProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    /** [live] asks each trusted person's server now, instead of reading the server's own last check. */
    suspend fun getRecoveryInfo(live: Boolean): RecoveryInfo = deserialize(getPlain("$RECOVERY/recovery-info?live=$live"))

    suspend fun isMonthlyReportOn(): Boolean = deserialize(getPlain("$RECOVERY/monthly-security-health-report-status"))

    suspend fun setMonthlyReport(on: Boolean) {
        val creds = requireCreds()
        throwForFailure(
            plainPostJson(
                url = apiUrl(creds.domain, "$RECOVERY/update-monthly-security-health-report-status?enabled=$on"),
                token = creds.accessToken,
                jsonBody = "{}",
            ),
        )
    }

    suspend fun getShardRequests(): List<ShardRequest> = deserialize(getChecked("$RECOVERY/shard-request-list"))

    suspend fun rejectShardRequest(request: ShardRequest) {
        val creds = requireCreds()
        throwForFailure(
            encryptedPostJson(
                url = apiUrl(creds.domain, "$RECOVERY/reject-shard-request"),
                token = creds.accessToken,
                jsonBody = OdinSystemSerializer.serialize(RejectShardRequest(odinId = request.dealer, shardId = request.shardId)),
                secret = creds.secret,
            ),
        )
    }

    suspend fun getAccountStatus(): AccountStatus = deserialize(getChecked("/security/account-status"))

    suspend fun getDnsHealth(): DnsHealth = deserialize(getChecked("/dns/status"))

    // The recovery routes the owner console calls without the shared secret, both ways.
    private suspend fun getPlain(endpoint: String): String {
        val creds = requireCreds()
        val response = plainGet(url = apiUrl(creds.domain, endpoint), token = creds.accessToken)
        throwForFailure(response)
        return response.body
    }

    private companion object {
        const val RECOVERY = "/security/recovery"
    }
}

@Serializable
private data class RejectShardRequest(
    val odinId: OdinId,
    @Serializable(with = UuidSerializer::class)
    val shardId: Uuid,
)
