package id.homebase.api.client.contacts

import id.homebase.api.client.NotFoundException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ContactKeysProviderTest {

    private val sam = OdinId("sam.dotyou.cloud")

    private suspend fun provider(errorCode: String) =
        provider("""{"status":404,"title":"Not found","errorCode":"$errorCode"}""", HttpStatusCode.NotFound, "application/problem+json")

    private suspend fun provider(body: String, status: HttpStatusCode, contentType: String = "application/json"): ContactKeysProvider {
        val engine = MockEngine { respond(body, status, headersOf(HttpHeaders.ContentType, contentType)) }
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "token", SecureByteArray(ByteArray(16))))
        }
        return ContactKeysProvider(HttpClient(engine), credentials)
    }

    @Test
    fun onlyNotConnectedIsNoKeys_anOfflineFriendIsAFailure() = runTest {
        assertNull(provider("notAConnectedIdentity").keys(sam))
        assertFailsWith<NotFoundException> { provider("remoteServerOfflineOrUnavailable").keys(sam) }
    }

    @Test
    fun theKeysFilesVersionIsReadFromTheAnswer() = runTest {
        val answer = provider("""{"versionTag":"0b6b1f0e-3c1a-4d2e-9f7a-5e2c8b1d4a90","format":1,"keys":[]}""", HttpStatusCode.OK).keys(sam)
        assertEquals(Uuid.parse("0b6b1f0e-3c1a-4d2e-9f7a-5e2c8b1d4a90"), answer?.versionTag)
        assertNull(provider("""{"format":1,"keys":[]}""", HttpStatusCode.OK).keys(sam)?.versionTag, "an older server sends none")
    }
}
