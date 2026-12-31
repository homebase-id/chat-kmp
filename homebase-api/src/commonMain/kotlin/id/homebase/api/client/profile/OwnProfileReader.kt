package id.homebase.api.client.profile

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "OwnProfileReader"

private val owner = AclViewer(ProfileVisibility.OWNER)

private val nameKeys = listOf(
    ProfileAttributeTypes.KEY_DISPLAY_NAME,
    ProfileAttributeTypes.KEY_GIVEN_NAME,
    ProfileAttributeTypes.KEY_SURNAME,
)

/** The signed-in user's own profile as its owner sees it. [name] is null when the device has no name attribute. */
data class OwnProfile(val name: ProfileAttribute?)

/**
 * The one reader of the signed-in user's own profile: the Profile drive's attribute files in the
 * device's database. It asks the server nothing, and it alone decides which of several attributes
 * of a type the owner sees: the owner may read them all, so the most restricted one wins.
 */
class OwnProfileReader(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    eventBus: EventBus,
) {
    private val driveId = SystemDriveConstants.profileDrive.alias

    /** Emits each time the Profile drive lands a change on the device: a socket batch, or a sync round that brought files. */
    val changes: Flow<Unit> = eventBus.events
        .filter { event ->
            when (event) {
                is BackendEvent.DataEvent.BatchReceived -> event.driveId == driveId
                is BackendEvent.DriveEvent.Stopped -> event.driveId == driveId && event.totalCount > 0
                else -> false
            }
        }
        .map { }

    /** Null when nobody is signed in, or when the database can't be read. */
    suspend fun read(): OwnProfile? {
        val credentials = credentialsManager.getActiveCredentials() ?: return null
        val attributes = try {
            QueryBatch(credentials.getIdentityId()).queryBatchAsync(
                dbm = databaseManager,
                driveId = driveId,
                noOfItems = 1000,
                fileSystemType = 0,
                filetypesAnyOf = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE),
            ).records.mapNotNull { it.toProfileAttribute() }.distinctBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = TAG) { "The own profile couldn't be read from the device" }
            return null
        }
        return OwnProfile(name = attributes.visibleAttribute(ProfileAttributeTypes.NAME, owner, nameKeys))
    }
}
