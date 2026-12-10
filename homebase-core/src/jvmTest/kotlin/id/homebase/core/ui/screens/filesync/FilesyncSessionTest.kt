package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AuthResult
import id.homebase.core.filesync.FilesyncProtocol
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilesyncSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")

    @AfterTest
    fun signOut() = runBlocking { FilesyncSession.forget() }

    @Test
    fun aSignInKeptTheOldWayMovesIntoItsOneEntryAndStillWorks() = runBlocking {
        val stored = keepFilesyncSignInInMemory()
        // Another test's restore may have looked for the old entries already.
        FilesyncSession.forget()
        stored["filesync_session_identity"] = frodo.domainName
        stored["filesync_session_token"] = "filesync-token"
        stored["filesync_session_shared_secret"] = Base64.encode(ByteArray(16) { 2 })
        stored["filesync_session_app_key"] = Base64.encode(ByteArray(16) { 3 })

        assertTrue(FilesyncSession.restore(frodo))

        assertEquals(setOf("app_session_filesync"), stored.keys)
        assertEquals("filesync-token", FilesyncSession.session.credentials.getActiveCredentials()?.clientAccessToken)
        assertContentEquals(ByteArray(16) { 3 }, FilesyncSession.session.appKey)
    }

    @Test
    fun anotherIdentitysOldSignInIsDroppedNotMoved() = runBlocking {
        val stored = keepFilesyncSignInInMemory()
        FilesyncSession.forget()
        stored["filesync_session_identity"] = "sam.dotyou.cloud"
        stored["filesync_session_token"] = "sams-token"
        stored["filesync_session_shared_secret"] = Base64.encode(ByteArray(16) { 2 })
        stored["filesync_session_app_key"] = Base64.encode(ByteArray(16) { 3 })

        assertFalse(FilesyncSession.restore(frodo))

        assertTrue(stored.isEmpty())
        assertNull(FilesyncSession.session.credentials.getActiveCredentials())
    }

    @Test
    fun aNewerSignInIsNotReplacedByTheOldEntries() = runBlocking {
        val stored = keepFilesyncSignInInMemory()
        FilesyncSession.forget()
        // Kept by an earlier run's sign-in, not yet loaded in this one.
        AppSession(FilesyncProtocol.AppSlug).also { it.store = MemoryStore(stored) }
            .save(AuthResult("new-token", Base64.encode(ByteArray(16) { 5 }), frodo, ByteArray(16) { 6 }))
        stored["filesync_session_identity"] = frodo.domainName
        stored["filesync_session_token"] = "old-token"
        stored["filesync_session_shared_secret"] = Base64.encode(ByteArray(16) { 2 })
        stored["filesync_session_app_key"] = Base64.encode(ByteArray(16) { 3 })

        assertTrue(FilesyncSession.restore(frodo))

        assertEquals("new-token", FilesyncSession.session.credentials.getActiveCredentials()?.clientAccessToken)
        assertEquals(setOf("app_session_filesync"), stored.keys)
    }
}
