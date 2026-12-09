package id.homebase.api.client

import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.request.get
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class JsFetchFailureTest {

    private class TestProvider(client: HttpClient) : OdinApiProviderBase(client, CredentialsManager()) {
        suspend fun ping(url: String): ApiResponse = request(block = { httpClient.get(url) }, secret = null)
    }

    // Nothing listens on port 9, so the browser rejects the fetch the way it does offline.
    @Test
    fun aFetchThatNeverReachesTheServer_isANetworkException() = runTest(timeout = 30.seconds) {
        val thrown = assertFailsWith<NetworkException> {
            TestProvider(HttpClient(Js)).ping("http://127.0.0.1:9/api/v2/health/ping")
        }
        assertTrue(thrown.isTransientNetworkFailure())
    }
}
