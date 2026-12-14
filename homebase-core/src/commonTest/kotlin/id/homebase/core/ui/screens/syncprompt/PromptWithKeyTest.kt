package id.homebase.core.ui.screens.syncprompt

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import id.homebase.api.sync.SyncPrompt
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.config.VAULT_MINI_APP
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class PromptWithKeyTest {
    private fun statuses(state: DriveState) = Uuid.random().let { mapOf(it to DriveStatus(it, "Chat", state)) }

    @Test
    fun anAppsMissingKeyAsksLastAfterTheOwnDrivesAndAnySetUp() {
        val synced = statuses(DriveState.Completed())
        assertEquals(SyncPrompt.SignInAgain to true, promptWithKey(synced, null, false, setUp = false, keyMissing = true))
        assertEquals(SyncPrompt.SetUp to false, promptWithKey(synced, null, false, setUp = true, keyMissing = true))
        val full = statuses(DriveState.Failed("failed", FailureKind.LocalDatabase))
        assertEquals(SyncPrompt.FreeUpSpace to false, promptWithKey(full, null, false, setUp = false, keyMissing = true))
        assertEquals(null to false, promptWithKey(synced, null, false, setUp = false, keyMissing = false))
    }

    @Test
    fun aPromptOnlyTheKeyAskedForEndsWithItsArrivalNotAfterTheResync() {
        val resyncing = statuses(DriveState.Synchronizing())
        assertEquals(null to false, promptWithKey(resyncing, SyncPrompt.SignInAgain, previousOnlyKey = true, setUp = false, keyMissing = false))
        // An own drive's Sign in again is still held while that drive syncs again.
        assertEquals(SyncPrompt.SignInAgain to false, promptWithKey(resyncing, SyncPrompt.SignInAgain, previousOnlyKey = false, setUp = false, keyMissing = false))
    }

    @Test
    fun anAppStillLackingItsKeyAfterASignInAgainFromTheListIsLeftToItsOwnScreen() {
        val lacking = listOf(VAULT_MINI_APP to "new", PHOTOS_MINI_APP to "first")
        assertEquals(listOf(VAULT_MINI_APP, PHOTOS_MINI_APP), stillToAsk(lacking, emptyMap()))
        // Vault was asked under "old" and its new sign-in still lacks the key; Photos' asked sign-in hasn't changed yet.
        assertEquals(listOf(PHOTOS_MINI_APP), stillToAsk(lacking, mapOf(VAULT_MINI_APP to "old", PHOTOS_MINI_APP to "first")))
    }

    @Test
    fun whichDrivesAreOnHereIsReadOnlyFromSettledStatuses() {
        val chat = Uuid.random()
        val vault = Uuid.random()
        val off = Uuid.random()
        fun on(vararg drives: Pair<Uuid, DriveState>) = drives.associate { (id, state) -> id to DriveStatus(id, "drive", state) }
        // A reconnect: emptied, then Chat's drives mounted unsynced before the app's.
        assertEquals(null, settledOnHere(emptyMap(), listOf(vault, off)))
        assertEquals(null, settledOnHere(on(chat to DriveState.Initialized), listOf(vault, off)))
        assertEquals(null, settledOnHere(on(chat to DriveState.Completed(), vault to DriveState.Synchronizing()), listOf(vault, off)))
        assertEquals(setOf(vault), settledOnHere(on(chat to DriveState.Completed(), vault to DriveState.Failed("locked")), listOf(vault, off)))
        assertEquals(emptySet(), settledOnHere(on(chat to DriveState.Completed()), listOf(vault, off)))
    }
}
