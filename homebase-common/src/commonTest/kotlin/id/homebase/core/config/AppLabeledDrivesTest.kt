package id.homebase.core.config

import kotlin.test.Test
import kotlin.test.assertEquals

// A gate builds its mounts from its app's drives when it's first used: one missing here crashes that app's first screen.
class AppLabeledDrivesTest {
    @Test
    fun everyMiniAppHasALabelForEachOfItsDrives() {
        for (app in MINI_APPS.map { it.app }) {
            assertEquals(app.drives, app.labeledDrives.map { it.drive }, app.slug)
        }
    }

    @Test
    fun everyDriveButTheThreeTheFirstScreenNeedsWaitsForItsApp() {
        val needed = mandatorySyncDrives.map { it.drive.alias }.toSet()
        // Drive's screens read the server: its drive is never mounted.
        val ofApps = MINI_APPS.flatMap { it.app.labeledDrives } - filesyncLabeledDrive + stickerLabeledDrive + momentsLabeledDrive
        assertEquals(ofApps.map { it.drive.alias }.toSet() - needed, drivesSyncedOnceOpened)
    }

    @Test
    fun onlyPhotosOpensADriveThatIsntItsOwn() {
        assertEquals(listOf(photosLabeledDrive, momentsLabeledDrive), PHOTOS_MINI_APP.app.drivesOpened)
        for (app in MINI_APPS.map { it.app } - PHOTOS_MINI_APP.app) assertEquals(app.labeledDrives, app.drivesOpened, app.slug)
    }
}
