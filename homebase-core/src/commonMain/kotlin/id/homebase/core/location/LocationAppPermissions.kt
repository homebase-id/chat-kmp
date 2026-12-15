package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.getLocationAppPermissionExtensionConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** What the Location app's own registration lacks for emergency access, checked on its own token. */
class LocationAppPermissions(apps: AppClients, private val shares: LocationEmergencyShares) {
    private val location = apps.of(LOCATION_APP.slug)

    val signedIn: Boolean get() = location.session.signedIn

    val needsSetUp: StateFlow<Boolean> get() = location.session.needsSetUp

    /** Set up with no sign-in; sign in again when it's from before the drive went private, so brought no key. Null: nothing, or unknown. */
    suspend fun needs(): LocationAppNeeds? = try {
        when {
            // Not ready but nothing read, as with a locked keychain, is neither.
            !location.session.ready() -> LocationAppNeeds.SetUp.takeIf { location.session.needsSetUp.value }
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
