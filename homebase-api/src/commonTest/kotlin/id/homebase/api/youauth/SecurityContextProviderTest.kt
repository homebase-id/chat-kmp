package id.homebase.api.youauth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SecurityContextProviderTest {

    @Test
    fun aZeroKnowledgeGrantKeepsItsWriteOnlyKey() = runTest {
        val body = """
            {
              "caller": { "odinId": "frodo.test", "securityLevel": "owner" },
              "permissionContext": { "permissionGroups": [ { "driveGrants": [ {
                "permissionedDrive": { "drive": { "alias": "cfceb937b868496b91cb3402f18320f8", "type": "e8475dc46cb4b6651c2d0dbd0f3aad5f" }, "permission": "readWrite" },
                "zkAppKeyEncryptedStorageKey": "drive-key",
                "zkStorageKeyEncryptedWriteOnlyPrivateKey": "write-only-key"
              } ] } ] }
            }
        """.trimIndent()
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val engine = MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json")) }

        val grant = SecurityContextProvider(HttpClient(engine), credentials).getSecurityContext()!!.driveGrants.single()

        assertEquals("drive-key", grant.zkAppKeyEncryptedStorageKey)
        assertEquals("write-only-key", grant.zkStorageKeyEncryptedWriteOnlyPrivateKey)
    }

    // Without it a private drive this device has no copy for reads as an ordinary one: no "sign in again".
    @Test
    fun aZeroKnowledgeGrantWithoutACopyYetSaysItIsZeroKnowledge() = runTest {
        val body = """
            {
              "caller": { "odinId": "frodo.test", "securityLevel": "owner" },
              "permissionContext": { "permissionGroups": [ { "driveGrants": [ {
                "permissionedDrive": { "drive": { "alias": "cfceb937b868496b91cb3402f18320f8", "type": "e8475dc46cb4b6651c2d0dbd0f3aad5f" }, "permission": "readWrite" },
                "isZeroKnowledge": true
              }, {
                "permissionedDrive": { "drive": { "alias": "5f1c0c7e1b6b4bfa9a0d0d1f8b0f7a10", "type": "e8475dc46cb4b6651c2d0dbd0f3aad5f" }, "permission": "read" }
              } ] } ] }
            }
        """.trimIndent()
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val engine = MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json")) }

        val grants = SecurityContextProvider(HttpClient(engine), credentials).getSecurityContext()!!.driveGrants

        assertEquals(listOf(true, false), grants.map { it.isZeroKnowledge })
    }

    @Test
    fun aRecentAnswerIsUsedAgainOnlyForTheSameSignInAndOnlyForSeconds() = runTest {
        var asked = 0
        var now = Instant.fromEpochSeconds(1_000)
        val clock = object : Clock { override fun now() = now }
        val credentials = CredentialsManager()
        suspend fun signIn(token: String) =
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), token, SecureByteArray(ByteArray(16) { 1 })))
        val engine = MockEngine { asked++; respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
        val provider = SecurityContextProvider(HttpClient(engine), credentials, clock)
        signIn("token")

        assertNull(provider.recentSecurityContext(), "nothing to use yet")
        val context = provider.readSecurityContext()
        assertSame(context, provider.recentSecurityContext())
        provider.getPeerSecurityContext(OdinId("sam.test"))
        assertSame(context, provider.recentSecurityContext(), "what someone else grants isn't it")
        provider.readSecurityContext()
        assertEquals(3, asked, "every other check asks")

        provider.dropGrants(emptyList())
        assertNull(provider.recentSecurityContext(), "it still has what was given up")
        provider.readSecurityContext()

        signIn("another token")
        assertNull(provider.recentSecurityContext())
        signIn("token")
        assertNotNull(provider.recentSecurityContext())
        now += 11.seconds
        assertNull(provider.recentSecurityContext())
    }

    @Test
    fun aForgottenAnswerIsAskedForAgainWhereARecentOneWouldDo() = runTest {
        var asked = 0
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val engine = MockEngine { asked++; respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
        val provider = SecurityContextProvider(HttpClient(engine), credentials)

        provider.readSecurityContext()
        provider.readSecurityContext(isRecentFine = true)
        assertEquals(1, asked, "seconds old: it will do")

        provider.forgetRecent()
        provider.readSecurityContext(isRecentFine = true)
        assertEquals(2, asked)
    }
}
