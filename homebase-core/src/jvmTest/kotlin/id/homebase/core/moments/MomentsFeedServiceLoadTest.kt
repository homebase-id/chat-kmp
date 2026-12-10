package id.homebase.core.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.moments.services.MomentsFeedService
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsProtocol
import id.homebase.core.moments.services.MomentsUserStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class MomentsFeedServiceLoadTest {

    private fun service(env: FeedTestEnv) = MomentsFeedService(
        databaseManager = env.databaseManager,
        credentialsManager = env.credentialsManager,
        eventBus = env.eventBus,
        userStateStore = MomentsUserStateStore(
            credentialsManager = env.credentialsManager,
            databaseManager = env.databaseManager,
            getFileHeaderByUid = { _, _ -> null },
            uploadFile = {},
            updateFileByUniqueId = {},
            stampLocalAppData = { _, _ -> null },
            enqueueOutbox = { false },
            eventBus = env.eventBus,
            scope = env.scope,
        ),
        scope = env.scope,
    )

    private fun moment() = HomebaseFile(
        fileId = Uuid.random(),
        driveId = momentsLabeledDrive.drive.alias,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        fileMetadata = FileMetadata(
            created = UnixTimeUtc(1_700_000_000_000L),
            appData = AppFileMetaData(uniqueId = Uuid.random(), fileType = MomentsProtocol.MomentPostFileType),
        ),
        serverMetadata = ServerMetadata(accessControlList = AccessControlList(requiredSecurityGroup = "owner")),
    )

    private suspend fun TestScope.awaitLoad(service: MomentsFeedService, until: (MomentsLoad) -> Boolean) {
        advanceUntilIdle()
        // The cold load's DB read finishes off the test clock.
        withContext(Dispatchers.Default) { withTimeout(10_000) { service.load.first(until) } }
    }

    @Test
    fun `an empty feed reads as loaded only after the cold load`() = runTest {
        val env = FeedTestEnv(this)
        try {
            env.login()
            val service = service(env)
            assertEquals(MomentsLoad.State.Loading, service.load.value.state)

            service.start()
            awaitLoad(service) { it.state != MomentsLoad.State.Loading }

            assertEquals(MomentsLoad(emptyList(), MomentsLoad.State.Loaded), service.load.value)
        } finally {
            env.close()
        }
    }

    @Test
    fun `with no one signed in the cold load still ends loading`() = runTest {
        val env = FeedTestEnv(this)
        try {
            val service = service(env)

            service.start()
            awaitLoad(service) { it.state != MomentsLoad.State.Loading }

            assertEquals(MomentsLoad.State.Loaded, service.load.value.state)
        } finally {
            env.close()
        }
    }

    @Test
    fun `a batch landing around the cold load keeps it loaded`() = runTest {
        val env = FeedTestEnv(this)
        try {
            env.login()
            val service = service(env)
            val drive = momentsLabeledDrive.drive.alias

            service.start()
            env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(driveId = drive, batchData = listOf(moment())))
            awaitLoad(service) { it.state != MomentsLoad.State.Loading }
            val later = moment()
            env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(driveId = drive, batchData = listOf(later)))
            awaitLoad(service) { load -> load.moments.any { it.id == later.fileMetadata.appData.uniqueId } }

            assertEquals(MomentsLoad.State.Loaded, service.load.value.state)
        } finally {
            env.close()
        }
    }
}
