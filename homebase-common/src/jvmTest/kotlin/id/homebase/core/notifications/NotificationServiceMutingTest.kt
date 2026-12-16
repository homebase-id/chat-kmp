package id.homebase.core.notifications

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.notifications.PushNotificationApi
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.config.AppConfig
import id.homebase.core.navigation.ActiveConversation
import id.homebase.core.settings.InMemorySettings
import id.homebase.core.settings.UserPreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// A chat push is held back only while its own conversation is on screen in Chats.
class NotificationServiceMutingTest {
    private val a = Uuid.random()
    private val b = Uuid.random()
    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun reset() {
        ActiveConversation.selectConversation(null)
        ActiveConversation.setDisplayingChatList(false)
        scopes.forEach { it.cancel() }
    }

    private fun kotlinx.coroutines.test.TestScope.service(): NotificationService {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job()).also { scopes += it }
        val httpClient = HttpClient(MockEngine { respondOk() })
        val credentials = CredentialsManager()
        return NotificationService(
            api = PushNotificationApi(httpClient, credentials),
            scope = scope,
            contactInfo = unusedContactInfo(),
            userPreferences = UserPreferences(InMemorySettings()),
            credentialsManager = credentials,
            pendingNotificationTap = PendingNotificationTap(scope = scope),
            notificationBackend = object : NotificationBackend {
                override fun addListener(listener: NotificationListener) = Unit
                override fun setLogger(log: (String) -> Unit) = Unit
                override fun showLocalNotification(id: Int, title: String, body: String, payloadData: Map<String, String>) = Unit
                override suspend fun getPushToken(): String? = null
                override suspend fun deletePushToken() = Unit
            },
            eventBus = EventBus(),
            authState = MutableStateFlow(YouAuthState.Unauthenticated),
            replacedSignIns = emptyFlow(),
            httpClient = httpClient,
            hasPush = false,
        )
    }

    private fun pushFor(conversation: Uuid): PayloadData = mapOf(
        "data" to OdinSystemSerializer.serialize(
            PushNotification(
                senderId = "sam.test",
                options = PushNotificationPayloadOptions(appId = AppConfig.APP.id.toString(), typeId = conversation.toString()),
            ),
        ),
    )

    private fun inChats(open: Uuid?) {
        ActiveConversation.setDisplayingChatList(true)
        ActiveConversation.selectConversation(open)
    }

    @Test
    fun the_open_conversation_is_held_back() = runTest {
        inChats(open = a)
        assertFalse(service().shouldPresentInForeground(pushFor(a)))
    }

    @Test
    fun another_conversation_alerts_while_one_is_open() = runTest {
        inChats(open = a)
        assertTrue(service().shouldPresentInForeground(pushFor(b)))
    }

    @Test
    fun the_chat_list_alone_holds_nothing_back() = runTest {
        inChats(open = null)
        assertTrue(service().shouldPresentInForeground(pushFor(a)))
    }

    @Test
    fun the_last_conversation_alerts_once_another_app_is_shown() = runTest {
        inChats(open = a)
        ActiveConversation.setDisplayingChatList(false)
        assertTrue(service().shouldPresentInForeground(pushFor(a)))
    }
}
