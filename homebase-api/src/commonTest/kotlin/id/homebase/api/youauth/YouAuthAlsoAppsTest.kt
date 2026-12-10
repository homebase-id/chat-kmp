package id.homebase.api.youauth

import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.crypto.EccKeySize
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.crypto.generateEccKeyPair
import id.homebase.api.crypto.performEcdhKeyAgreement
import id.homebase.api.crypto.publicKeyToJwk
import id.homebase.api.crypto.publicKeyToJwkBase64Url
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouAuthAlsoAppsTest {
    private val frodo = OdinId("frodo.dotyou.cloud")

    @Test
    fun theSignInNamesItsOtherAppsInOneParameter() {
        val query = params(alsoApps = listOf("filesync", "location")).toQueryString()
        assertTrue("also_apps=filesync%2Clocation" in query, query)
        assertTrue("also_apps" !in params().toQueryString())
    }

    @Test
    fun eachOtherAppGetsItsOwnTokenAndKeyOrItsOwnError() = runTest {
        val server = FakeTokenServer()
        val result = server.finalize(
            AppEntry("filesync", token = "filesync-token", secret = ByteArray(16) { 7 }, appKey = ByteArray(16) { 9 }),
            AppEntry("location", error = YouAuthAppError.REVOKED),
            AppEntry("photos", token = "photos-token", secret = ByteArray(16) { 1 }),
        )

        assertEquals("chat-token", Base64.decode(result.clientAuthToken).decodeToString())
        val apps = result.apps
        assertEquals(listOf("filesync", "location", "photos"), apps.map { it.clientId })

        val filesync = apps[0].result!!
        assertEquals("filesync-token", Base64.decode(filesync.clientAuthToken).decodeToString())
        assertContentEquals(ByteArray(16) { 7 }, Base64.decode(filesync.sharedSecret))
        assertContentEquals(ByteArray(16) { 9 }, filesync.zkAppKey)
        assertEquals(frodo, filesync.identity)

        assertEquals(YouAuthAppError.REVOKED, apps[1].error)
        assertNull(apps[1].result)
        // A token without its app's key can't write anything as that app.
        assertEquals(YouAuthAppError.ZK_APP_KEY_MISSING, apps[2].error)
    }

    @Test
    fun aServerThatDoesntKnowOtherAppsAnswersNone() = runTest {
        assertEquals(emptyList(), FakeTokenServer().finalize().apps)
    }

    private fun params(alsoApps: List<String> = emptyList()) = YouAuthorizationParams(
        clientId = "chat", clientInfo = "test", publicKey = "pk", permissionRequest = "{}", state = "s",
        redirectUri = "homebase://cb", zkAppKey = true, alsoApps = alsoApps,
    )

    private class AppEntry(val clientId: String, val token: String = "", val secret: ByteArray = ByteArray(0), val appKey: ByteArray? = null, val error: String? = null)

    /** The server's half of the token exchange: the same ECDH secret, each token locked with it, each key sealed to the sign-in. */
    private inner class FakeTokenServer {
        suspend fun finalize(vararg apps: AppEntry): AuthResult {
            val clientPassword = SecureByteArray(ByteArray(16) { 3 })
            val client = generateEccKeyPair(clientPassword, EccKeySize.P384, 1)
            val serverPassword = SecureByteArray(ByteArray(16) { 4 })
            val server = generateEccKeyPair(serverPassword, EccKeySize.P384, 1)
            val salt = ByteArray(16) { 5 }
            val exchanged = performEcdhKeyAgreement(server, serverPassword, client.publicKey, salt).unsafeBytes
            val clientPoint = ShareKeys.pointOfJwk(publicKeyToJwk(client.publicKey))

            suspend fun lock(data: ByteArray, iv: Byte) = Base64Bytes(AesCbc.encrypt(data, exchanged, ByteArray(16) { iv })) to Base64Bytes(ByteArray(16) { iv })
            val (secretCipher, secretIv) = lock(ByteArray(16) { 2 }, 10)
            val (tokenCipher, tokenIv) = lock("chat-token".encodeToByteArray(), 11)
            val entries = apps.mapIndexed { i, entry ->
                if (entry.error != null) return@mapIndexed YouAuthAppTokenResponse(entry.clientId, error = entry.error)
                val (sc, si) = lock(entry.secret, (20 + i).toByte())
                val (tc, ti) = lock(entry.token.encodeToByteArray(), (30 + i).toByte())
                YouAuthAppTokenResponse(entry.clientId, sc, si, tc, ti, entry.appKey?.let { Base64Bytes(ZkSeal.seal(it, clientPoint)) })
            }
            val body = OdinSystemSerializer.serialize(YouAuthTokenResponse(secretCipher, secretIv, tokenCipher, tokenIv, apps = entries))
            val http = HttpClient(MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())) }) {
                install(ContentNegotiation) { json(OdinSystemSerializer.json) }
            }
            return YouAuthProvider(http, frodo).finalizeAuthentication(frodo, client, clientPassword, publicKeyToJwkBase64Url(server.publicKey), Base64.encode(salt))
        }
    }
}
