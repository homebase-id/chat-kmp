package id.homebase.auth.login

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import id.homebase.api.sync.FirstLoad
import id.homebase.api.sync.SyncState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class LoginFirstLoadTest {
    private val syncStates = listOf(SyncState.Idle, SyncState.Syncing, SyncState.Completed, SyncState.Failed)

    private fun drive(label: String, state: DriveState) = DriveStatus(Uuid.random(), label, state)

    @Test
    fun aFirstLoadClosesTheScreenWhenItIsReadyAndNotBefore() {
        for (syncState in syncStates) for (isConnecting in listOf(true, false)) {
            assertFalse(loginSyncEnded(FirstLoad.Running(awaited = setOf(Uuid.random())), syncState, isConnecting), "$syncState, connecting=$isConnecting")
            for (listWritten in listOf(true, false)) {
                assertTrue(loginSyncEnded(FirstLoad.Ready(listWritten), syncState, isConnecting), "$syncState, connecting=$isConnecting")
            }
        }
    }

    @Test
    fun anyOtherSessionWaitsAsItDid() {
        for (isConnecting in listOf(true, false)) {
            assertTrue(loginSyncEnded(FirstLoad.NotOne, SyncState.Completed, isConnecting))
            assertTrue(loginSyncEnded(FirstLoad.NotOne, SyncState.Failed, isConnecting))
            assertFalse(loginSyncEnded(FirstLoad.NotOne, SyncState.Syncing, isConnecting))
        }
        assertFalse(loginSyncEnded(FirstLoad.NotOne, SyncState.Idle, isConnecting = true))
        assertTrue(loginSyncEnded(FirstLoad.NotOne, SyncState.Idle, isConnecting = false), "no connection can be made: it opens with what it has")
    }

    @Test
    fun aRowIsDoneOnceWhatTheFirstLoadWaitsForIsWrittenThoughItsDriveStillSyncs() {
        val chat = drive("Chat", DriveState.Synchronizing(12))
        val written = chat.loginProgress(written = true)
        assertTrue(written.completed)
        assertEquals(12, written.count)
        assertEquals(1f, written.progress)

        val awaited = chat.loginProgress(written = false)
        assertFalse(awaited.completed)
        assertEquals(12, awaited.count)
    }

    /** Contacts' or Profile's, when its app has no sign-in on this device: the engine doesn't wait for it ([FirstLoad.Running.awaited]). */
    @Test
    fun aListedDriveThatCantStartShowsAsNotStartedAndDoesNotKeepTheScreenUp() {
        val contacts = drive("Contacts", DriveState.Initialized)
        val row = contacts.loginProgress(written = false)
        assertFalse(row.completed)
        assertNull(row.error)
        assertNull(row.progress)
        assertEquals(0, row.count)

        val waitsForChatOnly = FirstLoad.Running(awaited = setOf(Uuid.random()))
        assertFalse(contacts.driveId in waitsForChatOnly.awaited)
        for (syncState in syncStates) {
            assertTrue(loginSyncEnded(FirstLoad.Ready(listWritten = true), syncState, isConnecting = true), "$syncState: closed with the row still not started")
        }
    }

    @Test
    fun aRowThatEndedShowsHowItDid() {
        for (written in listOf(true, false)) {
            assertEquals("refused", drive("Contacts", DriveState.Failed("refused")).loginProgress(written).error)
            val done = drive("Stickers", DriveState.Completed(2)).loginProgress(written)
            assertTrue(done.completed)
            assertNull(done.error)
            assertFalse(drive("Profile", DriveState.Initialized).loginProgress(written).completed)
        }
    }
}
