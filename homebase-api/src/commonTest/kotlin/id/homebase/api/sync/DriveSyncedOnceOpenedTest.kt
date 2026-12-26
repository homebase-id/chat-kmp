package id.homebase.api.sync

import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent.DriveEvent
import id.homebase.api.client.eventbus.BackendEvent.DriveResult
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class DriveSyncedOnceOpenedTest {
    private val chat = Uuid.random()
    private val vault = Uuid.random()
    private val eventBus = EventBus()

    /** The drives a round started on, in order; every round then hangs until the test ends it. */
    private val rounds = mutableListOf<Uuid>()

    private fun managed(syncedOnceOpened: Set<Uuid> = setOf(vault), block: suspend TestScope.(DriveSyncManager) -> Unit) {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val credentials = CredentialsManager()
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), "token", SecureByteArray(ByteArray(16))))
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                eventBus.events.collect { if (it is DriveEvent.Started) rounds += it.driveId }
            }
            val manager = DriveSyncManager(
                DriveQueryProvider(HttpClient(MockEngine { awaitCancellation() }), credentials), credentials, eventBus, backgroundScope, db,
                mandatoryDrives = mapOf(chat to "Chat"),
                syncedOnceOpened = syncedOnceOpened,
            )
            manager.mountDrive(vault, "Vault")
            manager.start()
            runCurrent()
            block(manager)
        }
        db.close()
    }

    private fun DriveSyncManager.firstSync() = firstSyncNow(listOf(vault))

    private fun TestScope.reconnect(manager: DriveSyncManager) {
        manager.pause()
        runCurrent()
        rounds.clear()
        backgroundScope.launch {
            manager.start()
            manager.syncAll()
        }
        runCurrent()
    }

    private suspend fun TestScope.ends(drive: Uuid, result: DriveResult, records: Int = 0) {
        eventBus.emit(DriveEvent.Stopped(drive, records, result))
        runCurrent()
    }

    @Test
    fun aWaitingDriveIsMountedAndLeftOutOfTheLoginRound() = managed { manager ->
        backgroundScope.launch { manager.syncAll() }
        runCurrent()

        assertEquals(listOf(chat), rounds)
        assertTrue(manager.driveStatuses.value.getValue(vault).waiting)
        assertEquals(DriveState.Initialized, manager.driveStatuses.value.getValue(vault).state)
    }

    @Test
    fun nothingButOpeningSyncsAWaitingDrive() = managed { manager ->
        manager.syncDrive(vault)
        manager.resyncDrive(vault)
        manager.syncAllFailed()
        runCurrent()
        assertEquals(emptyList(), rounds)

        reconnect(manager)
        assertEquals(listOf(chat), rounds)
    }

    @Test
    fun openingSyncsItOnce() = managed { manager ->
        manager.openDrive(vault)
        manager.openDrive(vault)
        runCurrent()

        assertEquals(listOf(vault), rounds)
        assertEquals(false, manager.driveStatuses.value.getValue(vault).waiting)
        assertIs<DriveState.Synchronizing>(manager.driveStatuses.value.getValue(vault).state)
    }

    @Test
    fun aReconnectSyncsAnOpenedDrive() = managed { manager ->
        manager.openDrive(vault)
        runCurrent()

        reconnect(manager)

        assertEquals(setOf(chat, vault), rounds.toSet())
    }

    @Test
    fun openedBeforeItIsMountedOrConnectedItSyncsWithTheRest() = managed { manager ->
        manager.pause()
        manager.unmountDrive(vault)
        manager.openDrive(vault)
        manager.mountDrive(vault, "Vault")

        reconnect(manager)

        assertEquals(setOf(chat, vault), rounds.toSet())
        assertEquals(false, manager.driveStatuses.value.getValue(vault).waiting)
    }

    @Test
    fun aSignOutMakesItWaitAgain() = managed { manager ->
        manager.openDrive(vault)
        runCurrent()
        manager.stop()
        rounds.clear()

        manager.mountDrive(vault, "Vault")
        backgroundScope.launch {
            manager.start()
            manager.syncAll()
        }
        runCurrent()

        assertEquals(listOf(chat), rounds)
        assertTrue(manager.driveStatuses.value.getValue(vault).waiting)
    }

    @Test
    fun theAppWideStateCompletesWithoutAWaitingDrive() = managed { manager ->
        backgroundScope.launch { manager.syncAll() }
        runCurrent()
        assertEquals(SyncState.Syncing, manager.syncState.value)
        ends(chat, DriveResult.Completed)

        assertEquals(SyncState.Completed, manager.syncState.value)
    }

    @Test
    fun openingADriveTheAppWideStateCountsTakesItStraightToSyncing() = managed { manager ->
        backgroundScope.launch { manager.syncAll() }
        runCurrent()
        ends(chat, DriveResult.Completed)
        val states = mutableListOf<SyncState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { manager.syncState.collect { states += it } }

        manager.openDrive(vault)
        runCurrent()

        assertEquals(listOf(SyncState.Completed, SyncState.Syncing), states)
    }

    @Test
    fun theFirstSyncOfSeveralDrivesIsHeardAsItChanges() = managed { manager ->
        val heard = mutableListOf<FirstSync>()
        backgroundScope.launch { manager.firstSync(listOf(vault, chat)).collect { heard += it } }
        runCurrent()
        manager.openDrive(vault)
        runCurrent()
        ends(vault, DriveResult.Completed)

        assertEquals(listOf(FirstSync.Running, FirstSync.Ended), heard, "chat never waited, so it holds nothing back")
    }

    @Test
    fun aPeersDriveNeverWaits() = managed { manager ->
        manager.unmountDrive(vault)
        manager.mountDrive(vault, "Vault", OdinId("frodo.dotyou.cloud"))
        runCurrent()

        assertEquals(listOf(vault), rounds)
        assertEquals(false, manager.driveStatuses.value.getValue(vault).waiting)
    }

    @Test
    fun withNoDriveWaitingAllOfThemSyncAtLogin() = managed(syncedOnceOpened = emptySet()) { manager ->
        backgroundScope.launch { manager.syncAll() }
        runCurrent()

        assertEquals(setOf(chat, vault), rounds.toSet())
        assertEquals(false, manager.drivesWait)
        assertEquals(FirstSync.Ended, manager.firstSync())
        assertEquals(FirstSync.Ended, manager.driveStatuses.value.getValue(vault).firstSync)
        ends(chat, DriveResult.Completed)
        assertEquals(SyncState.Syncing, manager.syncState.value, "the vault counts")
        ends(vault, DriveResult.Aborted("x", FailureKind.Server))
        assertEquals(SyncState.Failed, manager.syncState.value)
        assertEquals(FirstSync.Ended, manager.firstSync())
    }

    @Test
    fun theFirstSyncRunsUntilARoundCompletes() = managed { manager ->
        assertEquals(FirstSync.Running, manager.firstSync())

        manager.openDrive(vault)
        runCurrent()
        ends(vault, DriveResult.Aborted("x", FailureKind.Network))
        assertEquals(FirstSync.Failed(FailureKind.Network), manager.firstSync())

        eventBus.emit(DriveEvent.Started(vault))
        runCurrent()
        assertEquals(FirstSync.Running, manager.firstSync())

        // Cut off by a lost connection: the reconnect's round is still the first.
        manager.pause()
        runCurrent()
        assertEquals(FirstSync.Running, manager.firstSync())

        eventBus.emit(DriveEvent.Started(vault))
        ends(vault, DriveResult.Completed, records = 3)
        assertEquals(FirstSync.Ended, manager.firstSync())

        eventBus.emit(DriveEvent.Started(vault))
        ends(vault, DriveResult.Aborted("x", FailureKind.Server))
        assertEquals(FirstSync.Ended, manager.firstSync(), "a later round's failure isn't the first's")
    }

    @Test
    fun aRefusedFirstSyncFailedAndAnUnmountedDriveHasNone() = managed { manager ->
        manager.denyDrive(vault)
        runCurrent()
        assertEquals(FirstSync.Failed(FailureKind.PermissionDenied), manager.firstSync())

        manager.unmountDrive(vault)
        runCurrent()
        assertEquals(FirstSync.NotMounted, manager.firstSync())
    }

    @Test
    fun whatTheFirstSyncWroteIsReadBeforeItsEndIsHeard() = runTest {
        val source = MutableStateFlow<FirstSync>(FirstSync.Running)
        val heard = mutableListOf<Any>()
        backgroundScope.launch { source.onceRead { heard += "read" }.collect { heard += it } }
        runCurrent()
        source.value = FirstSync.Ended
        runCurrent()
        assertEquals(listOf(FirstSync.Running, "read", FirstSync.Ended), heard)

        heard.clear()
        backgroundScope.launch { source.onceRead { heard += "read" }.collect { heard += it } }
        runCurrent()
        assertEquals(listOf<Any>(FirstSync.Ended), heard, "a drive that never waited is read as before")
    }

    @Test
    fun severalDrivesLoadUntilTheLastAndFailTogether() {
        val failed = FirstSync.Failed(FailureKind.Server)
        assertEquals(FirstSync.Running, listOf(failed, FirstSync.Running).together())
        assertEquals(failed, listOf(FirstSync.Ended, failed).together())
        assertEquals(FirstSync.NotMounted, listOf(FirstSync.Ended, FirstSync.NotMounted).together())
        assertEquals(FirstSync.Ended, listOf(FirstSync.Ended, FirstSync.Ended).together())
    }
}
