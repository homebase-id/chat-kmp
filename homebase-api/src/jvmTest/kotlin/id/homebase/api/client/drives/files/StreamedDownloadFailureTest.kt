package id.homebase.api.client.drives.files

import id.homebase.api.client.NetworkException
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.io.IOException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.uuid.Uuid

// A download's failure says whose it was: the connection's is a NetworkException, as every other request's; the
// consumer's own, a local write's included, comes through as it was thrown.
class StreamedDownloadFailureTest {

    private suspend fun provider(engine: MockEngine): DriveFileHttpProvider {
        val cm = CredentialsManager()
        val creds = ApiCredentials.create(OdinId("me.example.com"), "test-token", SecureByteArray(ByteArray(16) { 1 }))
        cm.storeCredentials(creds)
        cm.setActiveCredentials(creds)
        return DriveFileHttpProvider(HttpClient(engine), cm)
    }

    private suspend fun DriveFileHttpProvider.download(consume: suspend (StreamedBody) -> Unit) =
        streamPayloadBody(Uuid.random(), Uuid.random(), "k", onProgress = null, lastModified = null, consume = consume)

    @Test
    fun noConnectionIsANetworkException() = runTest {
        val provider = provider(MockEngine { throw UnknownHostException("me.example.com") })
        assertIs<UnknownHostException>(assertFailsWith<NetworkException> { provider.download { } }.cause)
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
        val cut = CoroutineScope(Dispatchers.IO).writer {
            channel.writeFully(ByteArray(10))
            throw IOException("connection reset")
        }.channel
        val provider = provider(MockEngine { respond(cut, HttpStatusCode.OK) })
        assertFailsWith<NetworkException> { provider.download { body -> body.bytes.collect() } }
    }
}
