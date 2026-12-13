package id.homebase.api.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class SyncPromptAppSignInTest {
    private val chatDrive = Uuid.random()
    private val locationDrive = Uuid.random()

    private fun statuses(vararg drives: Uuid) = drives.associateWith { DriveStatus(it, "Drive", DriveState.Completed()) }

    @Test
    fun anAppWithADriveTurnedOnAndNoSignInAsksTheWholeAppToSignInAgain() {
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(statuses(chatDrive, locationDrive), signedOutAppDrives = setOf(locationDrive)))
    }

    @Test
    fun anAppWhoseDriveIsntTurnedOnAsksNothing() {
        assertNull(syncPrompt(statuses(chatDrive), signedOutAppDrives = setOf(locationDrive)))
    }

    @Test
    fun withEveryAppSignedInTheDrivesDecide() {
        assertNull(syncPrompt(statuses(chatDrive, locationDrive), signedOutAppDrives = emptySet()))
    }
}
