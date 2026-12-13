package id.homebase.core.ui.screens.syncprompt

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import id.homebase.api.sync.SyncPrompt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class SyncPromptWithAppsTest {
    private val chatDrive = Uuid.random()
    private val locationDrive = Uuid.random()

    private fun statuses(vararg drives: Uuid) = drives.associateWith { DriveStatus(it, "Drive", DriveState.Completed()) }

    @Test
    fun anAppWithADriveTurnedOnAndNoSignInAsksTheWholeAppToSignInAgain() {
        assertEquals(SyncPrompt.SignInAgain, syncPromptWithApps(statuses(chatDrive, locationDrive), signedOutAppDrives = setOf(locationDrive)))
    }

    @Test
    fun anAppWhoseDriveIsntTurnedOnAsksNothing() {
        assertNull(syncPromptWithApps(statuses(chatDrive), signedOutAppDrives = setOf(locationDrive)))
    }

    @Test
    fun withEveryAppSignedInTheDrivesDecide() {
        assertNull(syncPromptWithApps(statuses(chatDrive, locationDrive), signedOutAppDrives = emptySet()))
    }
}
