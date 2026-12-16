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
}
