package id.homebase.api.client.websockets

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.withTimeout

// The paths that write nothing to the index; a header's own write is DriveWebSocketUpsertWorkerTest's.
class DriveEventsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val synced = mutableListOf<Uuid>()
    private val drive = Uuid.random()
    private val secret = SecureByteArray(ByteArray(16))

    private fun events(fallback: Boolean) = DriveEvents(
        "WS[test]", CredentialsManager(), if (fallback) { id -> synced += id } else null,
        EventBus(), DatabaseManager({ createInMemoryDatabase() }), scope,
    )

    private fun event(type: ClientNotificationType, withDrive: Boolean = true) = ClientNotificationPayload(
        notificationType = type,
        data = if (withDrive) """{"targetDrive":{"alias":"$drive","type":"${Uuid.random()}"}}""" else "{}",
    )

    private fun pushed(drive: Uuid) = ClientNotificationPayload(
        notificationType = ClientNotificationType.fileAdded,
        data = OdinSystemSerializer.serialize(
            ClientDriveNotification(
                TargetDrive(drive, Uuid.random()),
                ServerFile(
                    fileId = Uuid.random(), driveId = drive, fileState = FileState.Active, fileSystemType = FileSystemType.Standard,
                    sharedSecretEncryptedKeyHeader = EncryptedKeyHeader.empty(), fileMetadata = FileMetadata(), serverMetadata = ServerMetadata(),
                ),
            ),
        ),
    )

    @AfterTest
    fun stop() = scope.cancel()

    @Test
    fun anEventWithNoHeaderSyncsItsDrive() = runBlocking {
        assertTrue(events(fallback = true).addressed(secret, event(ClientNotificationType.fileModified)))
        assertEquals(listOf(drive), synced)
    }

    // A peer's drive lives on another host: the owner's sync can't fetch it, the next syncAll does.
    @Test
    fun withoutAFallbackAnUnwrittenEventSyncsNothing() = runBlocking {
        assertTrue(events(fallback = false).addressed(secret, event(ClientNotificationType.fileAdded)))
        assertEquals(emptyList(), synced)
    }

    @Test
    fun onceClosedAnEventIsDropped() = runBlocking {
        val events = events(fallback = true)
        events.close()

        assertTrue(events.addressed(secret, event(ClientNotificationType.fileDeleted)))
        assertEquals(emptyList(), synced)
    }

    // Opening it fetches everything; one pushed file before that would look like all there is.
    @Test
    fun aFilePushedForADriveThatWaitsToBeOpenedIsNotStored() = runBlocking {
        val (waiting, open) = Uuid.random() to Uuid.random()
        val db = DatabaseManager({ createInMemoryDatabase() })
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), "token", secret))
        val eventBus = EventBus()
        val stored = scope.async(start = CoroutineStart.UNDISPATCHED) {
            eventBus.events.filterIsInstance<BackendEvent.DataEvent.BatchReceived>().first { it.driveId == open }
        }
        val manager = DriveSyncManager(
            DriveQueryProvider(HttpClient(MockEngine { awaitCancellation() }), credentials), credentials, eventBus, scope, db,
            mandatoryDrives = emptyMap(), syncedOnceOpened = setOf(waiting, open),
        )
        manager.openDrive(open)
        val events = SocketAppSet(SocketApp(Uuid.random()), emptyList(), credentials, manager, eventBus, db, scope, { true }).driveEvents

        for (drive in listOf(waiting, open)) events.addressed(secret, pushed(drive))

        withTimeout(10.seconds) { stored.await() }
        val identity = credentials.getActiveCredentials()!!.getIdentityId()
        assertEquals(listOf(0L, 1L), listOf(waiting, open).map { db.driveMainIndex.countByIdentityAndDrive(identity, it) })
        db.close()
    }

    @Test
    fun anEventNamingNoDriveIsSkipped() = runBlocking {
        assertTrue(events(fallback = true).addressed(secret, event(ClientNotificationType.statisticsChanged, withDrive = false)))
        assertEquals(emptyList(), synced)
    }

    // The statisticsChanged that comes with each reaction carries the new preview.
    @Test
    fun reactionsAreTakenAndWriteNothing() = runBlocking {
        assertTrue(events(fallback = true).addressed(secret, event(ClientNotificationType.reactionContentAdded)))
        assertEquals(emptyList(), synced)
    }

    @Test
    fun anInboxArrivalIsTakenAndSyncsNothing() = runBlocking {
        assertTrue(events(fallback = true).addressed(secret, event(ClientNotificationType.inboxItemReceived)))
        assertEquals(emptyList(), synced)
    }

    @Test
    fun whatIsNotADriveEventIsLeftForOthers() = runBlocking {
        assertFalse(events(fallback = true).addressed(secret, event(ClientNotificationType.connectionRequestReceived)))
    }
}
