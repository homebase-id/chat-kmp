package id.homebase.api.client.drives.files

import id.homebase.api.client.ClientException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ServerAnswer
import id.homebase.api.client.ServerException
import id.homebase.api.client.serverAnswer
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.test.runTest
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.uuid.Uuid

class StreamedDownloadFailureTest {

    private suspend fun provider(engine: MockEngine): DriveFileHttpProvider {
        val cm = CredentialsManager()
        val creds = ApiCredentials.create(OdinId("me.example.com"), "test-token", SecureByteArray(ByteArray(16) { 1 }))
        cm.setActiveCredentials(creds)
        return DriveFileHttpProvider(HttpClient(engine), cm)
    }

    private suspend fun DriveFileHttpProvider.download(consume: suspend (StreamedBody) -> Unit) =
        streamPayloadBody(Uuid.random(), Uuid.random(), "k", onProgress = null, lastModified = null, consume = consume)

    @Test
    fun noConnectionIsANetworkException() = runTest {
        val offline = IOException("unreachable host")
        val provider = provider(MockEngine { throw offline })
        assertEquals(offline.message, assertFailsWith<NetworkException> { provider.download { } }.cause.message)
    }

    @Test
    fun theConsumersOwnFailureIsNotTheNetworks() = runTest {
        val provider = provider(MockEngine { respond(ByteArray(10), HttpStatusCode.OK) })
        val thrown = assertFailsWith<IOException> {
            provider.download { body -> body.bytes.collect { throw IOException("No space left on device") } }
        }
        assertEquals("No space left on device", thrown.message)
    }

    @Test
    fun aBodyCutOffPartWayIsANetworkException() = runTest {
        val cut = backgroundScope.writer {
            channel.writeFully(ByteArray(10))
            throw IOException("connection reset")
        }.channel
        val provider = provider(MockEngine { respond(cut, HttpStatusCode.OK) })
        assertFailsWith<NetworkException> { provider.download { body -> body.bytes.collect() } }
    }

    @Test
    fun aRefusedDownloadKeepsTheServersAnswer() = runTest {
        val problem = """{"title":"Bad key","errorCode":"invalidPayloadKey","correlationId":"c-1"}"""
        val provider = provider(MockEngine { respond(problem, HttpStatusCode.BadRequest) })
        val answer = assertFailsWith<ClientException> { provider.download { } }.serverAnswer()
        assertEquals(ServerAnswer(400, "invalidPayloadKey", "c-1"), answer)
    }

    @Test
    fun aRefusalWhoseBodyBreaksStillGivesItsStatus() = runTest {
        val broken = backgroundScope.writer { throw IOException("connection reset") }.channel
        val provider = provider(MockEngine { respond(broken, HttpStatusCode.InternalServerError) })
        assertEquals(500, assertFailsWith<ServerException> { provider.download { } }.status)
    }
}
