package id.homebase.auth.login

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class ShownAtLoginTest {
    private val chat = DriveStatus(Uuid.random(), "Chat", DriveState.Initialized)

    @Test
    fun aDriveWaitingForItsAppHasNoRowThatWouldNeverFinish() {
        assertTrue(chat.shownAtLogin)
        assertFalse(chat.copy(waiting = true).shownAtLogin)
        assertFalse(chat.copy(ownedByApp = true).shownAtLogin)
    }
}
