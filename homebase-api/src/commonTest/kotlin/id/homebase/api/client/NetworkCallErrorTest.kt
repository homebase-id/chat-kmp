package id.homebase.api.client

import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.get
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith

class NetworkCallErrorTest {

    private class TestProvider(client: HttpClient) : OdinApiProviderBase(client, CredentialsManager()) {
        suspend fun ping(): ApiResponse = request(block = { httpClient.get("https://example.test/ping") }, secret = null)
    }

    private suspend fun pingThrowing(t: Throwable) = TestProvider(HttpClient(MockEngine { throw t })).ping()

    @Test
    fun anIOException_isANetworkException() = runTest {
        assertFailsWith<NetworkException> { pingThrowing(IOException("socket closed")) }
    }

    @Test
    fun anErrorCausedByAnIOException_staysFatal() = runTest {
        assertFailsWith<FatalProbe> { pingThrowing(FatalProbe(IOException("resource"))) }
    }

    private class FatalProbe(cause: Throwable) : Error("init failed", cause)
}
