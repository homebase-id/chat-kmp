package id.homebase.api.client.mail

import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MailProviderTokenTest {

    private suspend fun creds(token: String) = CredentialsManager().apply {
        setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), token, SecureByteArray(ByteArray(16))))
    }

    @Test
    fun aRefusedMailCallReportsTheRefusalAndStillFails() = runTest {
        var refusals = 0
        val provider = MailProvider(
            HttpClient(MockEngine { respond("", HttpStatusCode.Unauthorized) }),
            creds("email-token"),
            onRefused = { refusals++ },
        )

        assertFailsWith<UnauthorizedException> { provider.getMailboxStatus() }
        assertFailsWith<UnauthorizedException> { provider.setMode(MailboxMode.entries.first()) }
        assertEquals(2, refusals)
    }

    @Test
    fun theStatusGoesOutOnItsOwnCredentialsAndReportsNoRefusal() = runTest {
        val tokens = mutableListOf<String?>()
        var refusals = 0
        val provider = MailProvider(
            HttpClient(MockEngine { request -> tokens += request.headers["Authorization"]; respond("", HttpStatusCode.Unauthorized) }),
            creds("email-token"),
            statusCredentials = creds("chat-token"),
            onRefused = { refusals++ },
        )

        assertFailsWith<UnauthorizedException> { provider.getStatus() }
        assertEquals(0, refusals)
        assertEquals("Bearer chat-token", tokens.single())
    }
}
