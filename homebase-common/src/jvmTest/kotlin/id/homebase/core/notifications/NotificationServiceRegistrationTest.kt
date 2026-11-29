package id.homebase.core.notifications

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.notifications.PushNotificationApi
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.settings.InMemorySettings
import id.homebase.core.settings.UserPreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationServiceRegistrationTest {
    private class FixedTokenBackend : NotificationBackend {
        var listener: NotificationListener? = null
        override fun addListener(listener: NotificationListener) { this.listener = listener }
        override fun setLogger(log: (String) -> Unit) = Unit
        override fun showLocalNotification(id: Int, title: String, body: String, payloadData: Map<String, String>) = Unit
        override suspend fun getPushToken(): String = "fcm-token"
        override suspend fun deletePushToken() = Unit
    }

    @Test
    fun aTokenReportedAgainUnchangedStaysOffTheNetworkButTheForegroundSessionRefreshesIt() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())
        var subscribes = 0
        val httpClient = HttpClient(MockEngine { subscribes++; respondOk() })
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val backend = FixedTokenBackend()
        val service = NotificationService(
            api = PushNotificationApi(httpClient, credentials),
            scope = scope,
            contactInfo = allocateWithoutConstructor(),
            userPreferences = UserPreferences(InMemorySettings()),
            credentialsManager = credentials,
            pendingNotificationTap = PendingNotificationTap(scope = scope),
            notificationBackend = backend,
            eventBus = EventBus(),
            authState = MutableStateFlow(YouAuthState.Unauthenticated),
            replacedSignIns = emptyFlow(),
            httpClient = httpClient,
        )

        // The request goes out on a real IO thread: wait for it, and give a skipped one time to show up.
        suspend fun settled(): Int = withContext(Dispatchers.Default) {
            delay(300)
            subscribes
        }

        backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, settled(), "a new token registers")
        backend.listener!!.onNewToken("fcm-token")
        service.onVoipToken("voip")
        service.onVoipToken("voip")
        assertEquals(2, settled(), "only the VoIP token's arrival was a change")
        service.registerCurrentToken()
        assertEquals(3, settled(), "the foreground session refreshes it anyway")
        scope.coroutineContext[Job]?.cancel()
    }

    private fun allocateWithoutConstructor(): ContactInfoGateway {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, ContactInfoGateway::class.java) as ContactInfoGateway
    }
}
