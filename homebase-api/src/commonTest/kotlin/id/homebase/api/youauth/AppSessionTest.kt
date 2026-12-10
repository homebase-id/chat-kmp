package id.homebase.api.youauth

import id.homebase.api.MemoryStore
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
    private val memory = MemoryStore()
    private val stored = memory.values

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
    fun onlyARevokedOrUninstalledAppLosesItsToken() = runTest {
        val session = session()
        session.save(result)
        session.refuse(YouAuthAppError.SERVER_ERROR)
        session.refuse(YouAuthAppError.ZK_APP_KEY_MISSING)
        assertTrue(session.signedIn.value)

        session.refuse(YouAuthAppError.REVOKED)
        assertFalse(session.signedIn.value)
        assertNull(session.appKey)
        assertTrue(stored.isEmpty())

        session.save(result)
        session.refuse(YouAuthAppError.NOT_REGISTERED)
        assertFalse(session.signedIn.value)
        assertTrue(stored.isEmpty())
    }

    @Test
    fun anotherIdentitysSignInHeldInMemoryIsForgotten() = runTest {
        val session = session()
        session.save(result)
        assertFalse(session.restore(OdinId("sam.dotyou.cloud")))
        assertFalse(session.signedIn.value)
        assertTrue(stored.isEmpty())
    }

    @Test
    fun aSignInKeepsEachAppsAnswerInItsOwnSession() = runTest {
        val location = session()
        val filesync = AppSession("filesync").also { it.store = memory }
        filesync.save(result.copy(clientAuthToken = "old"))
        location.save(result.copy(clientAuthToken = "replaced"))
        val deleted = mutableListOf<String>()

        keepAlsoApps(
            frodo,
            listOf(filesync, location),
            listOf(
                AppAuthResult("LOCATION", result = result),
                AppAuthResult("filesync", error = YouAuthAppError.REVOKED),
                AppAuthResult("not-asked", result = result),
            ),
        ) { deleted += it.clientAccessToken }

        assertTrue(location.signedIn.value)
        assertEquals(result.clientAuthToken, location.credentials.getActiveCredentials()?.clientAccessToken)
        assertFalse(filesync.signedIn.value)
        assertEquals(setOf("app_session_location"), stored.keys)
        // The token the new one replaced goes; a revoked one is dead already.
        assertEquals(listOf("replaced"), deleted)
    }

    @Test
    fun anErrorAnswerStillDropsAnotherIdentitysToken() = runTest {
        val filesync = AppSession("filesync").also { it.store = memory }
        filesync.save(result.copy(identity = OdinId("sam.dotyou.cloud")))

        keepAlsoApps(frodo, listOf(filesync), listOf(AppAuthResult("filesync", error = YouAuthAppError.SERVER_ERROR))) { }

        assertFalse(filesync.signedIn.value)
        assertTrue(stored.isEmpty())
    }

    @Test
    fun anUnreadableSignInIsForgotten() = runTest {
        stored["app_session_location"] = """{"identity":"frodo.dotyou.cloud","token":"t","sharedSecret":"not base64!","appKey":"x"}"""
        assertFalse(session().restore(frodo))
        assertTrue(stored.isEmpty())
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
