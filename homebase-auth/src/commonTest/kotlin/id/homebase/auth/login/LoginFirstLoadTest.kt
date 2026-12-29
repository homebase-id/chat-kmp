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

    private fun drive(label: String, state: DriveState = DriveState.Synchronizing(3), part: FirstLoadPart? = null, ofApp: Boolean = false) =
        DriveStatus(Uuid.random(), label, state, ownedByApp = ofApp, firstLoadPart = part)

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
    fun inAFirstLoadTheRowsAreTheDrivesItWaitsFor() {
        val chat = drive("Chat", part = FirstLoadPart.Written)
        val contacts = drive("Contacts", part = FirstLoadPart.Awaited, ofApp = true)
        val profile = drive("Profile", DriveState.Failed("refused"), FirstLoadPart.Ended, ofApp = true)
        val stickers = drive("Stickers", DriveState.Completed(2), FirstLoadPart.Ended)
        val photos = drive("Photos", DriveState.Initialized, ofApp = true)
        val notAnApps = drive("Other", DriveState.Initialized)

        assertEquals(
            listOf("Chat", "Contacts", "Profile", "Stickers"),
            listOf(chat, contacts, profile, stickers, photos, notAnApps).loginRows().map { it.label },
        )
    }

    @Test
    fun inAnyOtherSessionTheRowsAreAsTheyWere() {
        val rows = listOf(drive("Chat"), drive("Contacts", ofApp = true), drive("Stickers"), drive("Photos", ofApp = true)).loginRows()
        assertEquals(listOf("Chat", "Stickers"), rows.map { it.label })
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
