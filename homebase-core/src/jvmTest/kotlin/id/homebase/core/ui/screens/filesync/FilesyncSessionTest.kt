package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilesyncSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")

    @AfterTest
    fun signOut() = runBlocking { FilesyncSession.forget() }

    @Test
    fun aSignInKeptTheOldWayIsDroppedForTheNextSignInToReplace() = runBlocking {
        val stored = keepFilesyncSignInInMemory()
        FilesyncSession.oldChecked = false
        stored["filesync_session_identity"] = frodo.domainName
        stored["filesync_session_token"] = "filesync-token"
        stored["filesync_session_shared_secret"] = "c2VjcmV0"
        stored["filesync_session_app_key"] = "a2V5"

        assertFalse(FilesyncSession.restore(frodo))
        assertTrue(stored.isEmpty())
    }
}
