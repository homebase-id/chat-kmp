package id.homebase.auth.login

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import id.homebase.api.sync.FirstLoad
import id.homebase.api.sync.FirstLoadPart
import id.homebase.api.sync.SyncState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class LoginFirstLoadTest {
    private val syncStates = listOf(SyncState.Idle, SyncState.Syncing, SyncState.Completed, SyncState.Failed)

    private fun drive(
        label: String,
        state: DriveState = DriveState.Synchronizing(3),
        part: FirstLoadPart? = null,
        ofApp: Boolean = false,
        listed: Boolean = part != null,
    ) = DriveStatus(Uuid.random(), label, state, ownedByApp = ofApp, inFirstLoad = listed, firstLoadPart = part)

    @Test
    fun aFirstLoadClosesTheScreenWhenItIsReadyAndNotBefore() {
        for (syncState in syncStates) for (isConnecting in listOf(true, false)) {
            assertFalse(loginSyncEnded(FirstLoad.Running, syncState, isConnecting), "$syncState, connecting=$isConnecting")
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
    fun theRowsAreTheDrivesAFirstLoadWaitsForInEverySessionAndFromTheStart() {
        val waitedFor = listOf(
            drive("Chat", DriveState.Initialized, listed = true),
            drive("Contacts", DriveState.Initialized, listed = true, ofApp = true),
            drive("Profile", DriveState.Initialized, listed = true, ofApp = true),
            drive("Stickers", DriveState.Initialized, listed = true),
        )
        val others = listOf(drive("Photos", DriveState.Initialized, ofApp = true), drive("Other", DriveState.Initialized))
        val names = listOf("Chat", "Contacts", "Profile", "Stickers")

        assertEquals(names, (waitedFor + others).loginRows().map { it.label }, "before the first sync has said what the session is")
        val inAFirstLoad = waitedFor.map { it.copy(state = DriveState.Synchronizing(1), firstLoadPart = FirstLoadPart.Awaited) }
        assertEquals(names, (inAFirstLoad + others).loginRows().map { it.label })
        val withACursor = waitedFor.map { it.copy(state = DriveState.Completed(1)) }
        assertEquals(names, (withACursor + others).loginRows().map { it.label }, "a session that is no first load")
        assertEquals(names - "Stickers", (waitedFor - waitedFor.last() + others).loginRows().map { it.label }, "Stickers turned off")
    }

    @Test
    fun aRowIsDoneOnceWhatTheFirstLoadWaitsForIsWrittenThoughItsDriveStillSyncs() {
        val written = drive("Chat", DriveState.Synchronizing(12), FirstLoadPart.Written).loginProgress()
        assertTrue(written.completed)
        assertEquals(12, written.count)
        assertEquals(1f, written.progress)

        val awaited = drive("Chat", DriveState.Synchronizing(12), FirstLoadPart.Awaited).loginProgress()
        assertFalse(awaited.completed)
        assertEquals(12, awaited.count)
        assertFalse(drive("Chat", DriveState.Synchronizing(12)).loginProgress().completed)
    }

    @Test
    fun aRowThatEndedShowsHowItDid() {
        assertEquals("refused", drive("Contacts", DriveState.Failed("refused"), FirstLoadPart.Ended, ofApp = true).loginProgress().error)
        val done = drive("Stickers", DriveState.Completed(2), FirstLoadPart.Ended).loginProgress()
        assertTrue(done.completed)
        assertNull(done.error)
        assertFalse(drive("Profile", DriveState.Initialized, FirstLoadPart.Awaited, ofApp = true).loginProgress().completed)
    }
}
