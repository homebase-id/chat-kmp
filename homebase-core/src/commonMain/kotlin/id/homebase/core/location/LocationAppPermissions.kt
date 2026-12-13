package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.getLocationAppPermissionExtensionConfig
import kotlinx.coroutines.CancellationException

/** What the Location app's own registration lacks for emergency access, checked on its own token. */
class LocationAppPermissions(apps: AppClients, private val shares: LocationEmergencyShares) {
    private val location = apps.of(LOCATION_APP.slug)

    /**
     * What the Location app needs on this device: its setup when it has no sign-in (it may be missing on the server too),
     * a sign-in again when its sign-in is from before its drive was made private and brought no key. Null when nothing,
     * or when it can't tell.
     */
    suspend fun needs(): LocationAppNeeds? = try {
        when {
            !location.session.ready() -> LocationAppNeeds.SetUp
            shares.waitsForDriveKey() -> LocationAppNeeds.SignInAgain
            else -> null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Whether the Location app has what emergency access needs: granted, missing (with the owner page), or unknown. */
    suspend fun check(identity: OdinId): LocationAppGrant = try {
        if (!location.session.ready()) LocationAppGrant.Unknown
        else when (val result = location.missingPermissions(identity, getLocationAppPermissionExtensionConfig())) {
            PermissionCheckResult.AllGranted -> LocationAppGrant.Granted
            is PermissionCheckResult.Missing -> LocationAppGrant.Missing(result.details.buildExtendPermissionUrl())
            PermissionCheckResult.Unknown -> LocationAppGrant.Unknown
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, "LocationAppPermissions") { "The Location app's permissions couldn't be checked" }
        LocationAppGrant.Unknown
    }
}

enum class LocationAppNeeds { SetUp, SignInAgain }

sealed interface LocationAppGrant {
    data object Granted : LocationAppGrant
    data class Missing(val ownerPage: String) : LocationAppGrant
    /** Signed out, offline, or the check failed: neither offered nor assumed. */
    data object Unknown : LocationAppGrant
}
