package id.homebase.core.notifications

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WebNotificationTapTest {

    private class TapsOnly : WebPushBridge {
        lateinit var tap: (String) -> Unit
        override fun onNotificationClick(handler: (String) -> Unit) { tap = handler }
        override fun capability() = WebPushCapability.DEFAULT
        override suspend fun requestPermission() = capability()
        override suspend fun subscribe(vapidKey: String) = WebPushSubscribeResult.Failure("")
        override suspend fun currentSubscription(): WebPushSubscriptionKeys? = null
        override suspend fun unsubscribe() = Unit
        override suspend fun showLocalNotification(title: String, body: String): String? = null
    }

    @Test
    fun tapsAreTakenAsSoonAsTheServiceIsMade() = runTest {
        val browser = TapsOnly()
        val received = mutableListOf<PayloadData>()
        val before = NotificationClickRouter.handler
        try {
            notificationService(backgroundScope, webPush = browser)
            NotificationClickRouter.handler = { received += it }
            browser.tap("payload")
        } finally {
            NotificationClickRouter.handler = before
        }
        assertEquals(listOf<PayloadData>(mapOf("data" to "payload")), received)
    }
}
