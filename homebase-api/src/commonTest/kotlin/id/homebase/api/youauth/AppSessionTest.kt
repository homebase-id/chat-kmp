package id.homebase.api.youauth

import id.homebase.api.client.UnauthorizedException
import kotlin.uuid.Uuid
import id.homebase.api.common.OdinId
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppSessionTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val sam = OdinId("sam.dotyou.cloud")

    private fun signIn(token: String) = AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(16) { 9 }))

    private fun answer(app: String, token: String) = AppAuthResult(app, signIn(token))

    private val held = AppSignIns(frodo, mapOf("filesync" to signIn("old-drive"), "location" to signIn("old-location")))

    @Test
    fun aNewTokenReplacesAnAppsAndAnErrorKeepsItUnlessTheAppIsGone() {
        val after = held.after(frodo, listOf(answer("FILESYNC", "new-drive"), AppAuthResult("location", error = YouAuthAppError.SERVER_ERROR)))
        assertEquals(mapOf("filesync" to signIn("new-drive"), "location" to signIn("old-location")), after.apps)

        assertEquals(setOf("location"), held.after(frodo, listOf(AppAuthResult("filesync", error = YouAuthAppError.REVOKED))).apps.keys)
        assertEquals(setOf("filesync"), held.after(frodo, listOf(AppAuthResult("location", error = YouAuthAppError.NOT_REGISTERED))).apps.keys)
        assertEquals(held.apps, held.after(frodo, listOf(AppAuthResult("filesync", error = YouAuthAppError.ZK_APP_KEY_MISSING))).apps)
    }

    @Test
    fun anAppTheServerSaysIsntInstalledIsRememberedUntilASignInBringsIt() = runTest {
        val gone = held.after(frodo, listOf(AppAuthResult("location", error = YouAuthAppError.NOT_REGISTERED)))
        assertEquals(setOf("location"), gone.notInstalled)
        assertEquals(setOf("location"), gone.after(frodo, listOf(AppAuthResult("location", error = YouAuthAppError.SERVER_ERROR))).notInstalled)
        assertEquals(emptySet(), gone.after(frodo, listOf(answer("location", "set-up-again"))).notInstalled)

        assertEquals(setOf("filesync"), held.after(frodo, listOf(AppAuthResult("filesync", error = YouAuthAppError.REVOKED))).notInstalled)

        val session = AppSession(HomebaseApp("location", Uuid.random()))
        assertFalse(session.loaded.value, "nothing read yet isn't signed out")
        session.show(gone)
        assertTrue(session.loaded.value)
        assertEquals(true, session.notInstalled.value)
        assertNull(session.signIn.value)
    }

    @Test
    fun anotherIdentitysSignInsAreNeverCarriedOver() {
        val after = held.after(sam, listOf(answer("location", "sams")))
        assertEquals(sam, after.identity)
        assertEquals(setOf("location"), after.apps.keys)
    }

    @Test
    fun theTokensANewSnapshotNoLongerHoldsAreTheOnesToDelete() {
        val after = held.after(frodo, listOf(answer("filesync", "new-drive")))
        assertEquals(listOf("old-drive"), goneSignIns(held, after).map { it.clientAccessToken })
        assertEquals(setOf("old-drive", "old-location"), goneSignIns(held, null).map { it.clientAccessToken }.toSet())
        assertEquals(setOf("old-drive", "old-location"), goneSignIns(held, held.after(sam, emptyList())).map { it.clientAccessToken }.toSet())
        assertTrue(goneSignIns(null, after).isEmpty())
    }

    @Test
    fun aSessionShowsItsOwnAppAndARefusalSignsItOutHere() = runTest {
        val session = AppSession(HomebaseApp("filesync", Uuid.random()))
        session.show(held)
        assertTrue(session.signedIn)
        assertEquals("old-drive", session.credentials.getActiveCredentials()?.clientAccessToken)

        session.refused(session.credentials.getActiveCredentials())
        assertFalse(session.signedIn)
        assertNull(session.credentials.getActiveCredentials())
    }

    @Test
    fun aProbeTheServerAnswersKeepsTheSignIn() = runTest {
        val session = AppSession(HomebaseApp("filesync", Uuid.random()))
        session.show(held)

        assertFalse(session.signOutIfRefused { })
        assertTrue(session.signedIn)
    }

    // As when a sign-in again replaced the token while the probe on the old one was out.
    @Test
    fun aProbeRefusingAReplacedTokenKeepsTheNewSignIn() = runTest {
        val session = AppSession(HomebaseApp("filesync", Uuid.random()))
        session.show(held)

        val signedOut = session.signOutIfRefused {
            session.show(held.after(frodo, listOf(answer("filesync", "new-drive"))))
            throw UnauthorizedException()
        }

        assertFalse(signedOut)
        assertEquals("new-drive", session.credentials.getActiveCredentials()?.clientAccessToken)
    }
}
