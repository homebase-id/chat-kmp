package id.homebase.core.notifications

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.notifications.PushNotificationApi
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.settings.InMemorySettings
import id.homebase.core.settings.UserPreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

// Its constructor is internal to homebase-api, and the tests never touch it.
internal fun unusedContactInfo(): ContactInfoGateway {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, ContactInfoGateway::class.java) as ContactInfoGateway
}

internal open class NoopNotificationBackend : NotificationBackend {
    override fun addListener(listener: NotificationListener) = Unit
    override fun setLogger(log: (String) -> Unit) = Unit
    override fun showLocalNotification(id: Int, title: String, body: String, payloadData: Map<String, String>) = Unit
    override suspend fun getPushToken(): String? = null
    override suspend fun deletePushToken() = Unit
}

internal fun notificationService(
    scope: CoroutineScope,
    httpClient: HttpClient = HttpClient(MockEngine { respondOk() }),
    credentials: CredentialsManager = CredentialsManager(),
    backend: NotificationBackend = NoopNotificationBackend(),
    prefs: UserPreferences = UserPreferences(InMemorySettings()),
    authState: YouAuthState = YouAuthState.Unauthenticated,
    hasPush: Boolean = false,
    webPush: WebPushBridge? = null,
) = NotificationService(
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
    hasPush = hasPush,
    webPush = webPush,
)
