package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilesyncSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val stored = mutableMapOf<String, String>()

    @AfterTest
    fun signOut() = runBlocking { FilesyncSession.forget() }

    @Test
    fun aSignInKeptTheOldWayMovesIntoItsOneEntryAndStillWorks() = runBlocking {
        FilesyncSession.store = object : AppSession.Store {
            override fun get(key: String) = stored[key]
            override fun put(key: String, value: String) { stored[key] = value }
            override fun remove(key: String) { stored.remove(key) }
        }
        stored["filesync_session_identity"] = frodo.domainName
        stored["filesync_session_token"] = "filesync-token"
        stored["filesync_session_shared_secret"] = Base64.encode(ByteArray(16) { 2 })
        stored["filesync_session_app_key"] = Base64.encode(ByteArray(16) { 3 })

        assertTrue(FilesyncSession.restore(frodo))

        assertEquals(setOf("app_session_filesync"), stored.keys)
        assertEquals("filesync-token", FilesyncSession.credentials.getActiveCredentials()?.clientAccessToken)
        assertContentEquals(ByteArray(16) { 3 }, FilesyncSession.appKey)
    }
}
