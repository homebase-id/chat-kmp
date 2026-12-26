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
    fun anAppLacksItsKeyWhenADriveOfItsOnHereFailedForWantOfIt() {
        val chat = Uuid.random()
        val vault = Uuid.random()
        val photos = Uuid.random()
        val apps = listOf(VAULT_MINI_APP to listOf(vault), PHOTOS_MINI_APP to listOf(photos))
        fun on(vararg drives: Pair<Uuid, DriveState>) = drives.associate { (id, state) -> id to DriveStatus(id, "drive", state) }
        val noKey = DriveState.Failed("locked", FailureKind.NoDriveKey)
        assertEquals(listOf(VAULT_MINI_APP), appsLackingKey(on(chat to DriveState.Completed(), vault to noKey, photos to DriveState.Completed()), apps, emptyList()))
        // Another failure, or a drive off here, asks nothing.
        assertEquals(emptyList(), appsLackingKey(on(chat to DriveState.Completed(), vault to DriveState.Failed("x", FailureKind.Network)), apps, emptyList()))
        assertEquals(emptyList(), appsLackingKey(on(chat to DriveState.Completed()), apps, listOf(VAULT_MINI_APP)))
        // Its drive syncing again, or a reconnect still mounting Chat's drives first, keeps what it was.
        assertEquals(listOf(VAULT_MINI_APP), appsLackingKey(on(chat to DriveState.Completed(), vault to DriveState.Synchronizing()), apps, listOf(VAULT_MINI_APP)))
        assertEquals(listOf(VAULT_MINI_APP), appsLackingKey(emptyMap(), apps, listOf(VAULT_MINI_APP)))
        assertEquals(listOf(VAULT_MINI_APP), appsLackingKey(on(chat to DriveState.Initialized), apps, listOf(VAULT_MINI_APP)))
        // A slow drive elsewhere holds nothing back: the key's own failure shows at once.
        assertEquals(listOf(PHOTOS_MINI_APP), appsLackingKey(on(chat to DriveState.Synchronizing(), vault to DriveState.Completed(), photos to noKey), apps, listOf(VAULT_MINI_APP)))
    }

    @Test
    fun anAppSignedOutHereHoldsNothingBackAndTheAskingEndsOnceItsDriveSettlesWithoutTheKeyFailure() {
        val chat = Uuid.random()
        val vault = Uuid.random()
        val photos = Uuid.random()
        val apps = listOf(VAULT_MINI_APP to listOf(vault), PHOTOS_MINI_APP to listOf(photos))
        fun on(vararg drives: Triple<Uuid, DriveState, Boolean>) =
            drives.associate { (id, state, app) -> id to DriveStatus(id, "drive", state, ownedByApp = app) }
        // Photos signed out never syncs past Initialized; Vault turned off isn't held on its account.
        val vaultOff = on(Triple(chat, DriveState.Completed(), false), Triple(photos, DriveState.Initialized, true))
        assertEquals(emptyList(), appsLackingKey(vaultOff, apps, listOf(VAULT_MINI_APP)))
        assertEquals(setOf(VAULT_MINI_APP), appsNoLongerLocked(vaultOff, apps))
        // Any other failure ends it too, so a later lock asks again; the drive still syncing doesn't.
        val offline = on(Triple(chat, DriveState.Completed(), false), Triple(vault, DriveState.Failed("x", FailureKind.Network), true))
        assertEquals(setOf(VAULT_MINI_APP, PHOTOS_MINI_APP), appsNoLongerLocked(offline, apps))
        val syncing = on(Triple(chat, DriveState.Completed(), false), Triple(vault, DriveState.Synchronizing(), true))
        assertEquals(setOf(PHOTOS_MINI_APP), appsNoLongerLocked(syncing, apps))
        assertEquals(setOf(VAULT_MINI_APP, PHOTOS_MINI_APP), appsNoLongerLocked(on(Triple(chat, DriveState.Completed(), false), Triple(vault, DriveState.Completed(), true)), apps))
        assertEquals(emptySet(), appsNoLongerLocked(on(Triple(chat, DriveState.Initialized, false)), apps))
    }

    @Test
    fun aDriveWaitingForItsAppToOpenIsNotOneStillMounting() {
        val stickers = Uuid.random()
        val apps = listOf(VAULT_MINI_APP to listOf(Uuid.random()))
        val waiting = statuses(DriveState.Completed()) + (stickers to DriveStatus(stickers, "Stickers", DriveState.Initialized, waiting = true))
        assertEquals(emptyList(), appsLackingKey(waiting, apps, listOf(VAULT_MINI_APP)))
        assertEquals(setOf(VAULT_MINI_APP), appsNoLongerLocked(waiting, apps))
    }
}
