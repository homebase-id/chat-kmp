package id.homebase.core.sync

import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent.DriveEvent
import id.homebase.api.client.eventbus.BackendEvent.DriveResult
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.drivesSyncedOnceOpened
import id.homebase.core.unwired
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation

/** A signed-in sync engine as on web, with [mounted] on; its rounds hang until [ends] says how they went. */
class WaitingDrives(private val scope: CoroutineScope, private val db: DatabaseManager, private vararg val mounted: LabeledDrive) {
    val eventBus = EventBus()
    private val credentials = CredentialsManager()
    val manager = DriveSyncManager(
        DriveQueryProvider(HttpClient(MockEngine { awaitCancellation() }), credentials), credentials, eventBus, scope, db,
        mandatoryDrives = emptyMap(), syncedOnceOpened = drivesSyncedOnceOpened,
    )

    // Its sign-in flow is unwired: it follows no login, and mounts only what it's asked to.
    private val coordinator = AuthConnectionCoordinator(
        credentials, unwired(), unwired(), manager, unwired(), eventBus, db, unwired(), unwired(), unwired(),
    )
    val activation = OptionalDriveActivation(manager, coordinator, unwired())

    suspend fun start() {
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), "token", SecureByteArray(ByteArray(16))))
        mounted.forEach { manager.mountDrive(it.drive.alias, it.label) }
        manager.start()
    }

    fun waiting(): Set<LabeledDrive> = mounted.filter { manager.driveStatuses.value.getValue(it.drive.alias).waiting }.toSet()

    suspend fun ends(drive: LabeledDrive, failure: FailureKind? = null) = eventBus.emit(
        DriveEvent.Stopped(drive.drive.alias, 0, failure?.let { DriveResult.Aborted("x", it) } ?: DriveResult.Completed),
    )
}
