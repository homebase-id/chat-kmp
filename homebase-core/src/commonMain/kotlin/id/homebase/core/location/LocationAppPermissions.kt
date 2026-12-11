package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.core.config.LOCATION_APP_SLUG
import id.homebase.core.config.getLocationAppPermissionExtensionConfig
import kotlinx.coroutines.CancellationException

/** What the Location app's own registration lacks for emergency access, checked on its own token. */
class LocationAppPermissions(apps: AppClients, private val shares: LocationEmergencyShares) {
    private val location = apps.of(LOCATION_APP_SLUG)

    /**
     * Whether the Location app needs a sign-in on this device: one from before it signed in on its own, or one
     * from before its drive was made private, which brought no key for it. False when it can't tell.
     */
    suspend fun needsSignIn(): Boolean = try {
        !location.session.ready() || shares.waitsForDriveKey()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** The owner page that grants what's missing; null when nothing is, or when it can't tell (signed out, offline). */
    suspend fun ownerPage(identity: OdinId): String? = try {
        if (!location.session.ready()) null
        else (location.missingPermissions(identity, getLocationAppPermissionExtensionConfig()) as? PermissionCheckResult.Missing)
            ?.details?.buildExtendPermissionUrl?.invoke()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, "LocationAppPermissions") { "The Location app's permissions couldn't be checked" }
        null
    }
}
