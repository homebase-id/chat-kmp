package id.homebase.api.youauth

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
    private val key = ByteArray(16) { 9 }

    private fun answer(app: String, token: String) =
        AppAuthResult(app, AuthResult(token, Base64.encode(ByteArray(16) { 7 }), frodo, key))

    private fun signIn(token: String) = AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(key))

    private val held = AppSignIns(frodo.domainName, mapOf("filesync" to signIn("old-drive"), "location" to signIn("old-location")))

    @Test
    fun aNewTokenReplacesAnAppsAndAnErrorKeepsItUnlessTheAppIsGone() {
        val after = held.after(
            frodo,
            listOf(answer("FILESYNC", "new-drive"), AppAuthResult("location", error = YouAuthAppError.SERVER_ERROR)),
        )
        assertEquals(mapOf("filesync" to signIn("new-drive"), "location" to signIn("old-location")), after.apps)

        assertEquals(setOf("location"), held.after(frodo, listOf(AppAuthResult("filesync", error = YouAuthAppError.REVOKED))).apps.keys)
        assertEquals(setOf("filesync"), held.after(frodo, listOf(AppAuthResult("location", error = YouAuthAppError.NOT_REGISTERED))).apps.keys)
        assertEquals(held.apps, held.after(frodo, listOf(AppAuthResult("filesync", error = YouAuthAppError.ZK_APP_KEY_MISSING))).apps)
    }

    @Test
    fun anAnswerWithoutTheAppsKeyIsNotKept() {
        val noKey = AppAuthResult("filesync", AuthResult("new-drive", "c2VjcmV0", frodo, zkAppKey = null))
        assertEquals(held.apps, held.after(frodo, listOf(noKey)).apps)
    }

    @Test
    fun anotherIdentitysSignInsAreNeverCarriedOver() {
        val after = held.after(sam, listOf(answer("location", "sams")))
        assertEquals(sam.domainName, after.identity)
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
    fun theSnapshotIsStoredAsOneEntryAndAnUnreadableOneReadsAsNone() {
        val memory = id.homebase.api.MemoryStore()
        val store = AppSignInStore(memory)
        store.save(held)
        assertEquals(setOf("app_sign_ins"), memory.values.keys)
        assertEquals(held, store.load())

        memory.values["app_sign_ins"] = "not json"
        assertNull(store.load())
        store.clear()
        assertTrue(memory.values.isEmpty())
    }

    @Test
    fun aSessionShowsWhatTheSignInSetsAndARefusalSignsItOutHere() = runTest {
        val session = AppSession("filesync")
        session.show(frodo, signIn("drive"))
        assertTrue(session.signedIn.value)
        assertEquals("drive", session.credentials.getActiveCredentials()?.clientAccessToken)

        session.refused()
        assertFalse(session.signedIn.value)
        assertNull(session.appKey)
        assertNull(session.credentials.getActiveCredentials())
    }
}
