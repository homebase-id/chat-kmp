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
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ContactKeysProviderTest {

    private val sam = OdinId("sam.dotyou.cloud")

    private suspend fun provider(errorCode: String): ContactKeysProvider {
        val engine = MockEngine {
            respond(
                """{"status":404,"title":"Not found","errorCode":"$errorCode"}""",
                HttpStatusCode.NotFound,
                headersOf(HttpHeaders.ContentType, "application/problem+json"),
            )
        }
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
}
