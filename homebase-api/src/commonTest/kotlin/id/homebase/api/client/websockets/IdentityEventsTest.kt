package id.homebase.api.client.websockets

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdentityEventsTest {
    private val bus = EventBus()
    private val events = IdentityEvents(bus, isInForeground = { true })

    private fun notification(type: ClientNotificationType, data: String = "") =
        ClientNotificationPayload(notificationType = type, data = data)

    @Test
    fun aConnectionRequestGoesOntoTheBus() = runTest {
        val consumed = events.addressed(
            notification(ClientNotificationType.connectionRequestReceived, """{"sender":"sam.test","recipient":"frodo.test"}"""),
        )

        assertTrue(consumed)
        assertEquals(BackendEvent.CircleNetworkEvent.ConnectionRequestReceived(OdinId("sam.test")), bus.events.first())
    }

    // The server names the request's sender, which is this identity, and the recipient who accepted it.
    @Test
    fun anAcceptedRequestNamesTheOneWhoAccepted() = runTest {
        events.addressed(
            notification(ClientNotificationType.connectionRequestAccepted, """{"sender":"frodo.test","recipient":"sam.test"}"""),
        )

        assertEquals(BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(OdinId("sam.test")), bus.events.first())
    }

    // A drive's file event is the drive events' to handle, not the identity's.
    @Test
    fun whatIsNotTheIdentitysNewsIsLeftForOthers() = runTest {
        assertFalse(events.addressed(notification(ClientNotificationType.fileAdded, "{}")))
    }
}
