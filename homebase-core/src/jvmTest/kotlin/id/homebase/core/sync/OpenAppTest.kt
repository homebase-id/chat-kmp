package id.homebase.core.sync

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.config.MINI_APPS
import id.homebase.core.config.VAULT_APP
import id.homebase.core.config.drivesSyncedOnceOpened
import id.homebase.core.config.labeledDrives
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.feed.newInMemoryJdbcDriver
import kotlin.test.assertFails
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class OpenAppTest {
    private val all = (MINI_APPS.flatMap { it.app.labeledDrives }.filter { it.drive.alias in drivesSyncedOnceOpened }).toTypedArray()

    @Test
    fun openingAnAppSyncsItsDrivesAndNoOther() = runTest {
        // The old Moments app's: nothing opens it.
        assertEquals(drivesSyncedOnceOpened - momentsLabeledDrive.drive.alias, all.map { it.drive.alias }.toSet(), "an app opens each drive that waits")
        for (app in MINI_APPS.map { it.app }) {
            val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), *all)
            drives.start()
            drives.activation.open(app)
            runCurrent()

            val opened = app.labeledDrives.filter { it in all }.toSet()
            assertEquals(all.toSet() - opened, drives.waiting(), app.slug)
            for (drive in opened) assertIs<DriveState.Synchronizing>(drives.activation.syncState(drive), "${app.slug}: ${drive.label}")
        }
    }

    @Test
    fun turningAnAppOnOpensItsDriveBeforeItIsMounted() = runTest {
        val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }))
        drives.start()
        // The mount that follows has no server here.
        assertFails { drives.activation.activate(vaultLabeledDrive) }

        drives.manager.mountDrive(vaultLabeledDrive.drive.alias, vaultLabeledDrive.label)
        runCurrent()

        assertIs<DriveState.Synchronizing>(drives.activation.syncState(vaultLabeledDrive))
    }

    @Test
    fun tryingAgainMountsADriveThatWasRefused() = runTest {
        val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), vaultLabeledDrive)
        drives.start()
        drives.activation.open(VAULT_APP)
        drives.manager.denyDrive(vaultLabeledDrive.drive.alias)
        assertEquals(false, drives.activation.isActivated(vaultLabeledDrive))

        drives.activation.syncAgain(VAULT_APP)
        runCurrent()

        assertIs<DriveState.Synchronizing>(drives.activation.syncState(vaultLabeledDrive))
    }

    @Test
    fun syncingAnAppLeavesADriveThatWasRefusedAlone() = runTest {
        val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), vaultLabeledDrive)
        drives.start()
        drives.activation.open(VAULT_APP)
        drives.manager.denyDrive(vaultLabeledDrive.drive.alias)

        drives.activation.syncMounted(VAULT_APP)
        runCurrent()

        assertEquals(false, drives.activation.isActivated(vaultLabeledDrive))
    }

    @Test
    fun aWaitingDriveStillCountsAsTurnedOn() = runTest {
        // The old Moments app's too: the notice about it asks whether its drive is on.
        val mounted = all + momentsLabeledDrive
        val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), *mounted)
        drives.start()
        runCurrent()

        for (drive in mounted) assertEquals(true, drives.activation.isActivated(drive), drive.label)
        drives.activation.syncAgain(VAULT_APP)
        runCurrent()
        assertEquals(mounted.toSet(), drives.waiting(), "asking to sync it opens nothing")
    }
}
