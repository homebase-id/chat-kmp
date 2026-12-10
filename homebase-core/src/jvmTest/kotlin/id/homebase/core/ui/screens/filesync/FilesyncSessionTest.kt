package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSignIn
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilesyncSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    // Never the machine's real secure storage: a dev app's old Filesync sign-in may live there.
    private val stored = MemoryStore().also { FilesyncSession.oldStore = it }.values

    @AfterTest
    fun realStorageAgain() { FilesyncSession.oldStore = MemoryStore() }

    private fun keptTheOldWay(identity: String) {
        stored["filesync_session_identity"] = identity
        stored["filesync_session_token"] = "filesync-token"
        stored["filesync_session_shared_secret"] = "c2VjcmV0"
        stored["filesync_session_app_key"] = "a2V5"
    }

    @Test
    fun aSignInKeptTheOldWayIsTakenOnceForItsIdentity() {
        keptTheOldWay(frodo.domainName)
        assertEquals(mapOf("filesync" to AppSignIn("filesync-token", "c2VjcmV0", "a2V5")), FilesyncSession.takeOld(frodo))
        assertTrue(stored.isEmpty())
        assertEquals(emptyMap(), FilesyncSession.takeOld(frodo))
    }

    @Test
    fun anotherIdentitysIsDroppedNotTaken() {
        keptTheOldWay("sam.dotyou.cloud")
        assertEquals(emptyMap(), FilesyncSession.takeOld(frodo))
        assertTrue(stored.isEmpty())
    }
}
