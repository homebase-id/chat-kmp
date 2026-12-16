package id.homebase.core.config

import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

// A gate builds its mounts from its app's drives when it's first used: one missing here crashes that app's first screen.
class AppLabeledDrivesTest {
    @Test
    fun everyMiniAppThatMountsHasALabelForEachOfItsDrives() {
        for (app in listOf(VAULT_APP, WEBDROP_APP, FEED_APP, LOCATION_APP, PhotobaseProtocol.App, EMAIL_APP)) {
            assertEquals(app.drives, app.labeledDrives.map { it.drive }, app.slug)
        }
    }
}
