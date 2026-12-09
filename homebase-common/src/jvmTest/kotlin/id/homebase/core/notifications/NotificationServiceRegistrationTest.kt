package id.homebase.core.notifications

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationServiceRegistrationTest {
    private class FixedTokenBackend : NotificationBackend {
        var listener: NotificationListener? = null
        override fun addListener(listener: NotificationListener) { this.listener = listener }
        override fun setLogger(log: (String) -> Unit) = Unit
        override fun showLocalNotification(id: Int, title: String, body: String, payloadData: Map<String, String>) = Unit
        var token: String? = "fcm-token"
        override suspend fun getPushToken(): String? = token
        override suspend fun deletePushToken() = Unit
    }

    private class Process(
        val service: NotificationService,
        val backend: FixedTokenBackend,
        val scope: CoroutineScope,
        val credentials: CredentialsManager,
    )

    private val subscribes = AtomicInteger()
    private var subscribeGate: CompletableDeferred<Unit>? = null
    private val prefs = UserPreferences(InMemorySettings())
    private val processes = mutableListOf<Process>()

    @AfterTest
    fun endProcesses() = processes.forEach { it.scope.cancel() }

    private suspend fun TestScope.process(authState: YouAuthState = YouAuthState.Unauthenticated): Process {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())
        val httpClient = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.contains("/push/subscribe")) {
                subscribeGate?.await()
                subscribes.incrementAndGet()
            }
            respondOk()
        })
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val backend = FixedTokenBackend()
        val service = NotificationService(
            api = PushNotificationApi(httpClient, credentials),
            scope = scope,
            contactInfo = unusedContactInfo(),
            userPreferences = prefs,
            credentialsManager = credentials,
            pendingNotificationTap = PendingNotificationTap(scope = scope),
            notificationBackend = backend,
            eventBus = EventBus(),
            authState = MutableStateFlow(authState),
            replacedSignIns = emptyFlow(),
            httpClient = httpClient,
            hasPush = true,
        )
        return Process(service, backend, scope, credentials).also { processes += it }
    }

    private suspend fun Process.sends(): Int {
        service.awaitRegistrations()
        return subscribes.get()
    }

    private fun Process.end() = scope.cancel()

    @Test
    fun withinAProcessOnlyAChangeGoesToTheServer() = runTest {
        val p = process()

        p.backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, p.sends(), "a new token registers")
        p.backend.listener!!.onNewToken("fcm-token")
        p.service.onVoipToken("voip")
        p.service.onVoipToken("voip")
        assertEquals(2, p.sends(), "only the VoIP token's arrival was a change")
        p.service.registerCurrentToken()
        assertEquals(2, p.sends(), "the foreground refresh doesn't repeat what this process sent")
    }

    @Test
    fun aNewProcessKeepsTheVoipTokenUntilPushKitReplaysItAndRefreshesOnce() = runTest {
        val first = process()
        first.service.onVoipToken("voip")
        assertEquals(1, first.sends())
        first.end()

        val next = process()
        next.backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, next.sends(), "the unchanged FCM report before PushKit's replay sends nothing")
        next.service.registerCurrentToken()
        assertEquals(2, next.sends(), "the foreground session refreshes it once per process")
    }

    @Test
    fun aSignedInStartRegistersOnlyWhenTheSubscriptionChanged() = runTest {
        val signedIn = YouAuthState.Authenticated(OdinId("frodo.test"), "token", "secret")
        val first = process(signedIn)
        assertEquals(1, first.sends(), "nothing stored yet: the start registers")
        first.end()

        assertEquals(1, process(signedIn).sends(), "the same subscription at the next start stays off the network")
    }

    @Test
    fun afterUnsubscribingTheSameTokenRegistersAgain() = runTest {
        val p = process()
        p.backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, p.sends())

        p.service.deleteToken()
        p.backend.listener!!.onNewToken("fcm-token")

        assertEquals(2, p.sends())
    }

    @Test
    fun aNewSignInToTheSameIdentityRegistersEvenWhenTheOldOneWasNeverUnsubscribed() = runTest {
        val p = process()
        p.service.registerCurrentToken()
        assertEquals(1, p.sends())

        p.credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.test"), "new-sign-in", SecureByteArray(ByteArray(16) { 2 })))
        p.service.registerCurrentToken()

        assertEquals(2, p.sends())
    }

    @Test
    fun logoutBlocksRegistrationsFromOnNewToken() = runTest {
        val p = process()
        p.backend.listener!!.onNewToken("fcm-token")
        assertEquals(1, p.sends())

        // Simulate logout: markLoggingOut before deleteToken so Firebase's fresh token is refused.
        p.service.markLoggingOut()
        p.service.deleteToken()
        p.backend.listener!!.onNewToken("fcm-token-2")
        assertEquals(1, p.sends(), "onNewToken during/after logout must not register")
    }

    @Test
    fun aForegroundRefreshAskedBeforeTheTokenExistsIsSentWithTheFirstReport() = runTest {
        val first = process()
        first.service.registerCurrentToken()
        assertEquals(1, first.sends())
        first.end()

        val next = process()
        next.backend.token = null // iOS before Firebase has its APNs token
        next.service.registerCurrentToken()
        assertEquals(1, next.sends())
        next.backend.token = "fcm-token"
        next.backend.listener!!.onNewToken("fcm-token")

        assertEquals(2, next.sends(), "the unchanged report carries the refresh the foreground asked for")
    }

    @Test
    fun anInvalidatedVoipTokenIsForgottenUntilPushKitGivesANewOne() = runTest {
        val first = process()
        first.service.onVoipToken("pushkit-1")
        assertEquals(1, first.sends())

        first.service.onVoipTokenInvalidated()
        assertEquals(2, first.sends(), "the invalidation re-registers")
        assertFalse("pushkit-1" in prefs.pushSubscription!!, "the registration the server accepted has no VoIP token")
        assertNull(prefs.pushVoipToken)
        first.end()

        val next = process()
        next.service.registerCurrentToken()
        assertEquals(3, next.sends())
        assertFalse("pushkit-1" in prefs.pushSubscription!!, "the dead token doesn't come back from storage")

        next.service.onVoipToken("pushkit-2")
        assertEquals(4, next.sends())
        assertEquals("pushkit-2", prefs.pushVoipToken)
    }

    @Test
    fun aVoipTokenInvalidatedWhileItIsBeingSentIsNotStoredBack() = runTest {
        val p = process()
        val gate = CompletableDeferred<Unit>().also { subscribeGate = it }
        p.service.onVoipToken("pushkit-1")

        p.service.onVoipTokenInvalidated()
        gate.complete(Unit)

        assertEquals(2, p.sends())
        assertNull(prefs.pushVoipToken)
        assertFalse("pushkit-1" in prefs.pushSubscription!!)
    }
}
