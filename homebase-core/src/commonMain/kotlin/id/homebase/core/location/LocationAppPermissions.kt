package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.core.config.LOCATION_APP_SLUG
import id.homebase.core.config.getLocationAppPermissionExtensionConfig
import kotlinx.coroutines.CancellationException

/** What the Location app's own registration lacks for emergency access, checked on its own token. */
class LocationAppPermissions(apps: AppClients) {
    private val location = apps.of(LOCATION_APP_SLUG)

    /** Whether the Location app is signed in on this device: a sign-in from before it signed in on its own isn't. */
    suspend fun signedIn(): Boolean = location.session.ready()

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
