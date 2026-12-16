package id.homebase.api.client.upgrade

import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient

/** [NUDGE]: an upgrade the owner may put off; [REQUIRED]: one the app insists on. */
enum class UpgradeStatus { NONE, NUDGE, REQUIRED, RUNNING }

/**
 * Probes the active identity to see whether a server-side data-version upgrade is
 * pending or actively running. While the upgrade hasn't completed, newly added system
 * drives (e.g. the Moments drive) may not yet exist for this tenant.
 */
class IdentityUpgradeProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    /**
     * GET /auth/verify-token — checks for upgrade headers.
     * [UpgradeStatus.RUNNING] takes precedence over a pending one. A pending one is [UpgradeStatus.NUDGE] only when its
     * level says so: a missing or unknown level is [UpgradeStatus.REQUIRED].
     */
    suspend fun checkUpgradeStatus(): UpgradeStatus {
        val creds = requireCreds()
        val response = plainGet(
            url = apiUrl(creds.domain, "/auth/verify-token"),
            token = creds.accessToken,
        )
        throwForFailure(response)
        return when {
            response.headers.contains(UPGRADE_RUNNING_HEADER) -> UpgradeStatus.RUNNING
            response.headers.contains(UPGRADE_REQUIRED_HEADER) ->
                if (response.headers[UPGRADE_LEVEL_HEADER].equals("nudge", ignoreCase = true)) UpgradeStatus.NUDGE else UpgradeStatus.REQUIRED
            else -> UpgradeStatus.NONE
        }
    }

    companion object {
        private const val UPGRADE_REQUIRED_HEADER = "X-REQUIRES-UPGRADE"
        private const val UPGRADE_RUNNING_HEADER = "X-UPGRADE-RUNNING"
        private const val UPGRADE_LEVEL_HEADER = "X-UPGRADE-LEVEL"
    }
}
