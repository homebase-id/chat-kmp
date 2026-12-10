package id.homebase.api.youauth

import id.homebase.api.MemoryStore
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.storage.SecureRead
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppSignInKeeperTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val sam = OdinId("sam.dotyou.cloud")
    private val drive = AppSession("filesync")
    private val location = AppSession("location")
    private val deleted = mutableListOf<String>()

    private class Store : MemoryStore() {
        var locked = false
        var full = false
        override fun read(key: String) = if (locked) SecureRead.Unavailable(IllegalStateException("locked")) else super.read(key)
        override fun put(key: String, value: String) {
            if (full) error("keychain full")
            super.put(key, value)
        }
    }

    private val store = Store()
    private var old: Map<String, AppSignIn>? = null
    private var oldRemoved = false

    private val keeper = AppSignInKeeper(
        listOf(drive, location), store,
        readOld = { old },
        removeOld = { oldRemoved = true },
        deleteLater = { credentials: ApiCredentials -> deleted += credentials.clientAccessToken },
    )

    private fun signIn(token: String) = AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(16) { 9 }))

    private fun stored(): AppSignIns? = store.values["app_sign_ins"]?.let { Json.decodeFromString(AppSignIns.serializer(), it) }

    private fun keep(signIns: AppSignIns) {
        store.values["app_sign_ins"] = Json.encodeToString(AppSignIns.serializer(), signIns)
    }

    @Test
    fun aStartShowsWhatIsStored() = runTest {
        keep(AppSignIns(frodo, mapOf("filesync" to signIn("drive"))))
        keeper.load(frodo)
        assertTrue(drive.signedIn)
        assertFalse(location.signedIn)
    }

    @Test
    fun theFirstStartTakesTheOldSignInAndRemovesItOnlyOnceKept() = runTest {
        old = mapOf("filesync" to signIn("old-drive"))
        keeper.load(frodo)
        assertEquals(mapOf("filesync" to signIn("old-drive")), stored()?.apps)
        assertTrue(oldRemoved)
        assertTrue(drive.signedIn)
    }

    @Test
    fun aStartWithNothingKeepsAnEmptySnapshotSoTheNextReadsOneEntry() = runTest {
        keeper.load(frodo)
        assertEquals(AppSignIns(frodo), stored())
        assertFalse(oldRemoved)
    }

    @Test
    fun anOldSignInStaysWhenSavingFails() = runTest {
        old = mapOf("filesync" to signIn("old-drive"))
        store.full = true
        assertFailsWith<IllegalStateException> { keeper.load(frodo) }
        assertFalse(oldRemoved)
        assertFalse(drive.signedIn)
    }

    @Test
    fun aLockedKeychainIsNeverOverwrittenAndIsReadAgainWhenAsked() = runTest {
        keep(AppSignIns(frodo, mapOf("filesync" to signIn("drive"))))
        store.locked = true
        keeper.load(frodo)
        assertFalse(drive.signedIn)
        assertEquals(setOf("filesync"), stored()?.apps?.keys)

        assertFalse(drive.ready())
        store.locked = false
        assertTrue(drive.ready())
    }

    @Test
    fun anotherIdentitysLeftoverSignInsAreDeletedOnTheServer() = runTest {
        keep(AppSignIns(sam, mapOf("filesync" to signIn("sams-drive"))))
        keeper.load(frodo)
        assertEquals(listOf("sams-drive"), deleted)
        assertEquals(AppSignIns(frodo), stored())
        assertFalse(drive.signedIn)
    }

    @Test
    fun aSignInReplacesTheSnapshotAndDeletesWhatItReplaced() = runTest {
        keep(AppSignIns(frodo, mapOf("filesync" to signIn("old-drive"), "location" to signIn("old-location"))))
        keeper.replace(frodo, listOf(AppAuthResult("filesync", signIn("new-drive")), AppAuthResult("location", error = YouAuthAppError.SERVER_ERROR)))
        assertEquals(mapOf("filesync" to signIn("new-drive"), "location" to signIn("old-location")), stored()?.apps)
        assertEquals(listOf("old-drive"), deleted)
        assertEquals("new-drive", drive.credentials.getActiveCredentials()?.clientAccessToken)
    }

    @Test
    fun aRefusedTokenLeavesTheSnapshotAndTheOtherAppsStay() = runTest {
        keep(AppSignIns(frodo, mapOf("filesync" to signIn("drive"), "location" to signIn("location"))))
        keeper.load(frodo)
        drive.refused()
        assertEquals(setOf("location"), stored()?.apps?.keys)
        assertFalse(drive.signedIn)
        assertTrue(location.signedIn)
    }

    @Test
    fun signingOutDeletesEveryTokenOnTheServerAndForgetsThem() = runTest {
        keep(AppSignIns(frodo, mapOf("filesync" to signIn("drive"), "location" to signIn("location"))))
        keeper.load(frodo)
        keeper.clear(deleteOnServer = true)
        assertNull(stored())
        assertEquals(setOf("drive", "location"), deleted.toSet())
        assertFalse(drive.signedIn || location.signedIn)
        // Nothing to read again after a sign-out.
        assertFalse(drive.ready())
    }
}
