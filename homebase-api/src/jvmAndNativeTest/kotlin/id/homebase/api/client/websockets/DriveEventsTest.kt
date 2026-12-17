package id.homebase.api.client.websockets

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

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
