package id.homebase.api.youauth

import id.homebase.api.common.OdinId
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val stored = mutableMapOf<String, String>()
    private val memory = object : AppSession.Store {
        override fun get(key: String) = stored[key]
        override fun put(key: String, value: String) { stored[key] = value }
        override fun remove(key: String) { stored.remove(key) }
    }

    private fun session() = AppSession("location").also { it.store = memory }

    private val result = AuthResult(Base64.encode("location-token".encodeToByteArray()), Base64.encode(ByteArray(16) { 7 }), frodo, ByteArray(16) { 9 })

    @Test
    fun aSavedSignInComesBackOnTheNextRunInOneEntry() = runTest {
        session().save(result)
        assertEquals(setOf("app_session_location"), stored.keys)

        val next = session()
        assertTrue(next.restore(frodo))
        assertTrue(next.signedIn.value)
        assertEquals(result.clientAuthToken, next.credentials.getActiveCredentials()?.clientAccessToken)
        assertContentEquals(ByteArray(16) { 9 }, next.appKey)
    }

    @Test
    fun anotherIdentitysSignInIsForgotten() = runTest {
        session().save(result)
        val next = session()
        assertFalse(next.restore(OdinId("sam.dotyou.cloud")))
        assertTrue(stored.isEmpty())
    }

    @Test
    fun aRevokedOrMissingAppIsForgottenButAServerFailureKeepsTheToken() = runTest {
        val session = session()
        session.save(result)
        session.refuse(YouAuthAppError.SERVER_ERROR)
        assertTrue(session.signedIn.value)
        assertEquals(YouAuthAppError.SERVER_ERROR, session.refused.value)

        session.refuse(YouAuthAppError.REVOKED)
        assertFalse(session.signedIn.value)
        assertNull(session.appKey)
        assertTrue(stored.isEmpty())
        assertEquals(YouAuthAppError.REVOKED, session.refused.value)
    }

    @Test
    fun aSignInKeepsEachAppsAnswerInItsOwnSession() = runTest {
        val location = session()
        val filesync = AppSession("filesync").also { it.store = memory }
        filesync.save(result.copy(clientAuthToken = "old"))

        keepAlsoApps(
            listOf(filesync, location),
            listOf(
                AppAuthResult("LOCATION", result = result),
                AppAuthResult("filesync", error = YouAuthAppError.REVOKED),
                AppAuthResult("not-asked", result = result),
            ),
        )

        assertTrue(location.signedIn.value)
        assertFalse(filesync.signedIn.value)
        assertEquals(YouAuthAppError.REVOKED, filesync.refused.value)
        assertEquals(setOf("app_session_location"), stored.keys)
    }

    @Test
    fun signingOutForgetsIt() = runTest {
        val session = session()
        session.save(result)
        session.forget()
        assertFalse(session.signedIn.value)
        assertNull(session.credentials.getActiveCredentials())
        assertTrue(stored.isEmpty())
    }
}
