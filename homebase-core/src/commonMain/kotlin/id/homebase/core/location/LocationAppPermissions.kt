package id.homebase.core.location

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.PermissionExtensionManager
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.core.config.LOCATION_APP_ID
import id.homebase.core.config.locationAppPermissions
import id.homebase.core.config.returnUrl
import io.ktor.client.HttpClient

/** What the Location app's own registration lacks for emergency access, checked on its own token. */
class LocationAppPermissions(httpClient: HttpClient) {
    private val manager = SecurityContextProvider(httpClient, locationAppSession.credentials)

    /** The owner page that grants what's missing; null when nothing is, or when it can't tell (signed out, offline). */
    suspend fun ownerPage(identity: OdinId): String? {
        if (!locationAppSession.ready()) return null
        val result = PermissionExtensionManager(manager, identity.domainName).getMissingPermissions(
            PermissionExtensionConfig(
                appId = LOCATION_APP_ID,
                appName = "Location",
                drives = emptyList(),
                permissions = locationAppPermissions,
                returnUrl = ::returnUrl,
                requester = REQUESTER,
            ),
        )
        return (result as? PermissionCheckResult.Missing)?.details?.buildExtendPermissionUrl?.invoke()
    }

    companion object {
        const val REQUESTER = "location-app"
    }
}
