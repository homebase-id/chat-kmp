@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.api.client.profile

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.createInMemoryDatabase
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** An attribute on the signed-in user's Profile drive. The index keeps a row unless the incoming one's [updated] is newer. */
internal fun ownProfileFile(
    id: Uuid,
    type: String,
    data: Map<String, String>,
    acl: AccessControlList,
    updated: Long = 1L,
    state: FileState = FileState.Active,
    aesKey: ByteArray = ByteArray(16),
    payloads: List<PayloadDescriptor>? = null,
) = HomebaseFile(
    fileId = id,
    driveId = SystemDriveConstants.profileDrive.alias,
    fileState = state,
    fileSystemType = FileSystemType.Standard,
    keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(aesKey.copyOf())),
    fileMetadata = FileMetadata(
        updated = UnixTimeUtc(updated),
        versionTag = Uuid.random(),
        appData = AppFileMetaData(
            uniqueId = id,
            fileType = ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE,
            content = buildJsonObject {
                put("type", type)
                putJsonObject("data") { data.forEach { (key, value) -> put(key, value) } }
            }.toString(),
        ),
        payloads = payloads,
    ),
    serverMetadata = ServerMetadata(accessControlList = acl),
)

internal suspend fun DatabaseManager.land(identityId: Uuid, file: HomebaseFile) {
    MainIndexMetaHelpers.HomebaseFileProcessor(this).baseUpsertEntryZapZap(identityId, file.driveId, file, cursor = null)
}

internal fun TestScope.inMemoryDatabase(): DatabaseManager {
    val dispatcher = StandardTestDispatcher(testScheduler)
    return DatabaseManager({ createInMemoryDatabase() }, dispatcher = dispatcher, readDispatcher = dispatcher)
}
