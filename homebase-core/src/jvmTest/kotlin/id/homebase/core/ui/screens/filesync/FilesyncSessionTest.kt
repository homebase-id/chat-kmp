package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSignIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilesyncSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    // Never the machine's real secure storage: a dev app's old Filesync sign-in may live there.
    private val stored = MemoryStore().also { FilesyncSession.oldStore = it }.values

    private fun keptTheOldWay(identity: String) {
        stored["filesync_session_identity"] = identity
        stored["filesync_session_token"] = "filesync-token"
        stored["filesync_session_shared_secret"] = "c2VjcmV0"
        stored["filesync_session_app_key"] = "a2V5"
    }

    @Test
    fun aSignInKeptTheOldWayIsReadForItsIdentityAndRemovedApart() {
        keptTheOldWay(frodo.domainName)
        assertEquals(mapOf("filesync" to AppSignIn("filesync-token", "c2VjcmV0", "a2V5")), FilesyncSession.readOld(frodo))
        assertEquals(4, stored.size)
        FilesyncSession.removeOld()
        assertTrue(stored.isEmpty())
        assertNull(FilesyncSession.readOld(frodo))
    }

    @Test
    fun anEntryThatCantBeReadYetIsNotTakenForMissing() {
        keptTheOldWay(frodo.domainName)
        FilesyncSession.oldStore = object : id.homebase.api.storage.KeyValueStore by MemoryStore(stored) {
            override fun read(key: String) =
                if (key == "filesync_session_shared_secret") id.homebase.api.storage.SecureRead.Unavailable(IllegalStateException("locked"))
                else MemoryStore(stored).read(key)
        }
        kotlin.test.assertFailsWith<IllegalStateException> { FilesyncSession.readOld(frodo) }
    }

    @Test
    fun anotherIdentitysIsNotTaken() {
        keptTheOldWay("sam.dotyou.cloud")
        assertEquals(emptyMap(), FilesyncSession.readOld(frodo))
    }
}
