package id.homebase.core.sync

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.config.MINI_APPS
import id.homebase.core.config.drivesOpened
import id.homebase.core.config.emailLabeledDrive
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.photosLabeledDrive
import id.homebase.core.config.publicChannelLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.feed.newInMemoryJdbcDriver
import kotlin.test.assertFails
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class OpenAppTest {
    private val all = arrayOf(
        photosLabeledDrive, momentsLabeledDrive, feedLabeledDrive, publicChannelLabeledDrive, vaultLabeledDrive,
        locationLabeledDrive, emailLabeledDrive, webDropLabeledDrive,
    )

    @Test
    fun openingAnAppSyncsItsDrivesAndNoOther() = runTest {
        for (app in MINI_APPS.map { it.app }) {
            val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), *all)
            drives.start()
            drives.activation.open(app)
            runCurrent()

            val opened = app.drivesOpened.filter { it in all }.toSet()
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
    fun aWaitingDriveStillCountsAsTurnedOn() = runTest {
        val drives = WaitingDrives(backgroundScope, DatabaseManager({ newInMemoryJdbcDriver() }), *all)
        drives.start()
        runCurrent()

        for (drive in all) assertEquals(true, drives.activation.isActivated(drive), drive.label)
        drives.activation.syncAgain(vaultLabeledDrive)
        runCurrent()
        assertEquals(all.toSet(), drives.waiting(), "asking to sync it opens nothing")
    }
}
