package id.homebase.api.client

import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.request.get
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class JsFetchFailureTest {

    private class TestProvider(client: HttpClient) : OdinApiProviderBase(client, CredentialsManager()) {
        suspend fun ping(url: String): ApiResponse = request(block = { httpClient.get(url) }, secret = null)
    }

    // A closed high port: Chrome refuses the connection, as it does offline (low ports like 9 are blocked before connecting).
    @Test
    fun aFetchThatNeverReachesTheServer_isANetworkException() = runTest(timeout = 30.seconds) {
        HttpClient(Js).use { client ->
            assertFailsWith<NetworkException> { TestProvider(client).ping("http://127.0.0.1:59999/api/v2/health/ping") }
        }
    }
}
