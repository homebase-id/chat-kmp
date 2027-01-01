package id.homebase.api.client.profile

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactImageRef
import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "OwnProfileReader"

// The name is also sent to others in text: the public one.
private val anybody = AclViewer(ProfileVisibility.ANONYMOUS)

private val nameKeys = listOf(
    ProfileAttributeTypes.KEY_DISPLAY_NAME,
    ProfileAttributeTypes.KEY_GIVEN_NAME,
    ProfileAttributeTypes.KEY_SURNAME,
)

/** [name] is the public one; [photo] is the one for the user's own screens. */
data class OwnProfile(val name: ProfileAttribute?, val photo: ContactImageRef?)

/** The one reader of the signed-in user's own profile: from the Profile drive on the device, never from the server. */
class OwnProfileReader(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    eventBus: EventBus,
) {
    private val driveId = SystemDriveConstants.profileDrive.alias

    val changes: Flow<Unit> = eventBus.events
        .filter { event ->
            when (event) {
                is BackendEvent.DataEvent.BatchReceived -> event.driveId == driveId
                is BackendEvent.DriveEvent.Stopped -> event.driveId == driveId && event.totalCount > 0
                else -> false
            }
        }
        .map { }

    /** Null when [odinId] isn't the signed-in user, or when the database can't be read. */
    suspend fun read(odinId: OdinId): OwnProfile? {
        val credentials = credentialsManager.getActiveCredentials()?.takeIf { it.domain == odinId } ?: return null
        val attributes = try {
            QueryBatch(credentials.getIdentityId()).queryBatchAsync(
                dbm = databaseManager,
                driveId = driveId,
                noOfItems = 1000,
                fileSystemType = 0,
                filetypesAnyOf = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE),
            ).records.mapNotNull { it.toProfileAttribute() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = TAG) { "The own profile couldn't be read from the device" }
            return null
        }
        return OwnProfile(
            name = attributes.visibleAttribute(ProfileAttributeTypes.NAME, anybody, nameKeys),
            photo = attributes.filterNot { it.isForSomePeople }.visiblePhoto(AclViewer(ProfileVisibility.OWNER))?.photoImage(),
        )
    }
}

// Such a picture is meant for the people it is limited to, not for the user's own screens.
private val ProfileAttribute.isForSomePeople: Boolean
    get() = !acl.circleIdList.isNullOrEmpty() || !acl.odinIdList.isNullOrEmpty()

private fun ProfileAttribute.photoImage(): ContactImageRef? {
    val payloadKey = string(ProfileAttributeTypes.KEY_PROFILE_IMAGE) ?: return null
    return ContactImageRef(
        driveId = driveId ?: return null,
        fileId = fileId ?: return null,
        payload = payloads?.firstOrNull { it.keyEquals(payloadKey) } ?: return null,
        previewThumbnail = null,
        keyHeader = keyHeader,
        isEncrypted = isEncrypted,
    )
}
