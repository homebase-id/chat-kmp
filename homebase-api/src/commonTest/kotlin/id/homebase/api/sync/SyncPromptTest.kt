package id.homebase.api.sync

import id.homebase.api.client.FailureKind
import id.homebase.api.common.OdinId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class SyncPromptTest {
    private fun statuses(vararg states: DriveState, owner: OdinId? = null) =
        states.associate { state -> Uuid.random().let { it to DriveStatus(it, "Drive", state, owner) } }

    private fun failed(reason: FailureKind) = DriveState.Failed("failed", reason)

    @Test
    fun anExpiredSessionOrAMissingKeyAsksToSignInAgain() {
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(statuses(failed(FailureKind.SessionExpired), DriveState.Completed())))
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(statuses(failed(FailureKind.NoDriveKey))))
    }

    // Its app is signed in: its own screen shows the failure, and the rest of the app has synced.
    @Test
    fun anotherAppsDriveNeitherPromptsNorHoldsBackTheApp() {
        val waiting = Uuid.random().let { it to DriveStatus(it, "Location", failed(FailureKind.SessionExpired), ownedByApp = true) }
        val notStarted = Uuid.random().let { it to DriveStatus(it, "Vault", DriveState.Initialized, ownedByApp = true) }
        val all = statuses(DriveState.Completed()) + waiting + notStarted

        assertNull(syncPrompt(all))
        assertEquals(SyncState.Completed, computeSyncState(all))
    }

    @Test
    fun aFullDiskOnAnotherAppsDriveStillAsksToFreeUpSpace() {
        val full = Uuid.random().let { it to DriveStatus(it, "Location", failed(FailureKind.LocalDatabase), ownedByApp = true) }
        assertEquals(SyncPrompt.FreeUpSpace, syncPrompt(statuses(DriveState.Completed()) + full))
    }

    @Test
    fun aFailedLocalWriteAsksToFreeUpSpace() {
        assertEquals(SyncPrompt.FreeUpSpace, syncPrompt(statuses(failed(FailureKind.LocalDatabase), DriveState.Completed())))
    }

    @Test
    fun manyDrivesFailingAskOnceAndSigningInComesFirst() {
        val all = statuses(failed(FailureKind.LocalDatabase), failed(FailureKind.SessionExpired), failed(FailureKind.NoDriveKey))
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(all))
    }

    @Test
    fun whatClearsUpByItselfOrNoOneCanFixAsksNothing() {
        val kinds = listOf(FailureKind.Network, FailureKind.Server, FailureKind.PermissionDenied, FailureKind.StorageFull, FailureKind.Other)
        for (kind in kinds) assertNull(syncPrompt(statuses(failed(kind))), "$kind")
        assertNull(syncPrompt(statuses(DriveState.Completed(), DriveState.Synchronizing(), DriveState.Initialized)))
        assertNull(syncPrompt(emptyMap()))
    }

    @Test
    fun aPeerOwnersDriveAsksNothing() {
        assertNull(syncPrompt(statuses(failed(FailureKind.SessionExpired), failed(FailureKind.LocalDatabase), owner = OdinId("frodo.dotyou.cloud"))))
    }

    @Test
    fun aPromptStaysWhileItsDrivesSyncAgainAndGoesOnceTheyHave() {
        val syncing = statuses(DriveState.Synchronizing(), DriveState.Completed())
        assertEquals(SyncPrompt.FreeUpSpace, syncPrompt(syncing, previous = SyncPrompt.FreeUpSpace))
        assertNull(syncPrompt(statuses(DriveState.Completed()), previous = SyncPrompt.FreeUpSpace))
        assertNull(syncPrompt(syncing, previous = null))
    }

    @Test
    fun aPeerOwnersDriveSyncingDoesNotKeepAPrompt() {
        val peerSyncing = statuses(DriveState.Synchronizing(), owner = OdinId("frodo.dotyou.cloud")) + statuses(DriveState.Completed())
        assertNull(syncPrompt(peerSyncing, previous = SyncPrompt.SignInAgain))
    }

    @Test
    fun anAppToSetUpAsksForItsSetupUnlessTheOwnDrivesNeedSomething() {
        assertEquals(SyncPrompt.SetUp, syncPrompt(statuses(DriveState.Completed()), setUp = true))
        assertNull(syncPrompt(statuses(DriveState.Completed()), setUp = false))
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(statuses(failed(FailureKind.SessionExpired)), setUp = true))
        assertEquals(SyncPrompt.FreeUpSpace, syncPrompt(statuses(failed(FailureKind.LocalDatabase)), setUp = true))
    }

    @Test
    fun anAppWhoseSignInLacksAKeyAsksToSignInAgainAfterTheOwnDrivesAndAnySetUp() {
        assertEquals(SyncPrompt.SignInAgain, syncPrompt(statuses(DriveState.Completed()), keyMissing = true))
        assertEquals(SyncPrompt.SetUp, syncPrompt(statuses(DriveState.Completed()), setUp = true, keyMissing = true))
        assertEquals(SyncPrompt.FreeUpSpace, syncPrompt(statuses(failed(FailureKind.LocalDatabase)), keyMissing = true))
        assertNull(syncPrompt(statuses(DriveState.Completed()), keyMissing = false))
    }

    @Test
    fun aSetUpDoneIsntHeldWhileTheOwnDrivesSyncAgain() {
        assertNull(syncPrompt(statuses(DriveState.Synchronizing()), previous = SyncPrompt.SetUp))
    }
}
