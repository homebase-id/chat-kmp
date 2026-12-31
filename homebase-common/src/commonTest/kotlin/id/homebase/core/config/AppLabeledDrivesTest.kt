package id.homebase.core.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

// A gate builds its mounts from its app's drives when it's first used: one missing here crashes that app's first screen.
class AppLabeledDrivesTest {
    @Test
    fun everyMiniAppHasALabelForEachOfItsDrives() {
        for (app in MINI_APPS.map { it.app }) {
            assertEquals(app.drives, app.labeledDrives.map { it.drive }, app.slug)
        }
    }

    // Owned, its reads would go on Homepage's sign-in, and the card would lose the home page's photo without one.
    @Test
    fun homepageOwnsNoDriveHere() = assertEquals(emptyList(), HOMEPAGE_APP.drives)

    @Test
    fun everyDriveButThoseChatNeedsWaitsForItsApp() {
        val needed = mandatorySyncDrives.map { it.drive.alias }.toSet()
        // Drive's screens read the server: its drive is never mounted.
        val ofApps = MINI_APPS.flatMap { it.app.labeledDrives } - filesyncLabeledDrive
        assertEquals(ofApps.map { it.drive.alias }.toSet() - needed, drivesSyncedOnceOpened)
        assertFalse(stickerLabeledDrive.drive.alias in drivesSyncedOnceOpened, "a sticker not known to be saved is saved twice")
    }
}
