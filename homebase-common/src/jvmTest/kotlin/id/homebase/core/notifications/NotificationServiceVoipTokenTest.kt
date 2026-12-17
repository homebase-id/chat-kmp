package id.homebase.core.notifications

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationServiceVoipTokenTest {

    private class ThrowingBackend : NoopNotificationBackend() {
        var pushTokenCalls = 0
        override suspend fun getPushToken(): String? {
            pushTokenCalls++
            error("no FCM token")
        }
    }

    @Test
    fun onVoipToken_whenPushTokenFetchThrows_doesNotThrowOrRegister() = runTest {
        val escaped = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            UnconfinedTestDispatcher(testScheduler) + Job() + CoroutineExceptionHandler { _, e -> escaped += e },
        )
        var requests = 0
        val httpClient = HttpClient(MockEngine { requests++; respondOk() })
        val backend = ThrowingBackend()
        val service = notificationService(scope, httpClient, backend = backend)

        val callsAfterInit = backend.pushTokenCalls

        service.onVoipToken("voip-token")

        assertEquals(callsAfterInit + 1, backend.pushTokenCalls)
        assertTrue(escaped.isEmpty(), "push token failure escaped into the scope: $escaped")
        assertEquals(0, requests)
        scope.coroutineContext[Job]?.cancel()
    }
}
