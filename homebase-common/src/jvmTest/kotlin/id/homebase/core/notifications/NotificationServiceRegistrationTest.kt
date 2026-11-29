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
import io.ktor.client.request.HttpRequestData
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
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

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

    private val subscribes = AtomicInteger()
    private val prefs = UserPreferences(InMemorySettings())
    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun cancel() = scopes.forEach { it.coroutineContext[Job]?.cancel() }

    private suspend fun kotlinx.coroutines.test.TestScope.service(authState: YouAuthState = YouAuthState.Unauthenticated): Pair<NotificationService, FixedTokenBackend> {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job()).also { scopes += it }
        val httpClient = HttpClient(MockEngine { request -> record(request); respondOk() })
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val backend = FixedTokenBackend()
        return NotificationService(
            api = PushNotificationApi(httpClient, credentials),
            scope = scope,
            contactInfo = allocateWithoutConstructor(),
            userPreferences = prefs,
            credentialsManager = credentials,
            pendingNotificationTap = PendingNotificationTap(scope = scope),
            notificationBackend = backend,
            eventBus = EventBus(),
            authState = MutableStateFlow(authState),
            replacedSignIns = emptyFlow(),
            httpClient = httpClient,
            hasPush = true,
        ) to backend
    }

    @Suppress("UNUSED_PARAMETER")
    private fun record(request: HttpRequestData) {
        subscribes.incrementAndGet()
    }

    // The request goes out on a real IO thread: wait for an expected count, then a little longer for one that shouldn't come.
    private suspend fun sends(expected: Int): Int = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (subscribes.get() < expected) delay(10) }
        delay(200)
        subscribes.get()
    }

    @Test
    fun aTokenReportedAgainUnchangedStaysOffTheNetworkButTheForegroundSessionRefreshesIt() = runTest {
        val (service, backend) = service()

        backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, sends(1), "a new token registers")
        backend.listener!!.onNewToken("fcm-token")
        service.onVoipToken("voip")
        service.onVoipToken("voip")
        assertEquals(2, sends(2), "only the VoIP token's arrival was a change")
        service.registerCurrentToken()
        assertEquals(3, sends(3), "the foreground session refreshes it anyway")
    }

    @Test
    fun afterARestartTheStoredVoipTokenStandsUntilPushKitReplaysIt() = runTest {
        val (first, firstBackend) = service()
        first.onVoipToken("voip")
        assertEquals(1, sends(1))

        val (_, backend) = service() // a new process: no VoIP token in memory yet
        backend.listener!!.onNewToken("fcm-token")

        assertEquals(1, sends(1), "the unchanged FCM report before PushKit's replay sends nothing")
    }

    @Test
    fun aSignedInStartRegistersOnlyWhenTheTokenChangedSinceTheLastAcceptedOne() = runTest {
        val signedIn = YouAuthState.Authenticated(OdinId("frodo.test"), "token", "secret")
        service(signedIn)
        assertEquals(1, sends(1), "nothing stored yet: the start registers")

        service(signedIn)
        assertEquals(1, sends(1), "the same token at the next start stays off the network")
    }

    private fun allocateWithoutConstructor(): ContactInfoGateway {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, ContactInfoGateway::class.java) as ContactInfoGateway
    }
}
