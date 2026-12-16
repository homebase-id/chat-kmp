package id.homebase.core.location

import id.homebase.api.youauth.AppClients
import id.homebase.core.config.LOCATION_APP
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** What the Location app's own sign-in lacks for emergency access: its permissions are its gate's. */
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
}

enum class LocationAppNeeds { SetUp, SignInAgain }
