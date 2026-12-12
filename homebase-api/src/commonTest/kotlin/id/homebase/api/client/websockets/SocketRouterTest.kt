package id.homebase.api.client.websockets

import id.homebase.api.common.SecureByteArray
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class SocketRouterTest {
    private val chatId = Uuid.random()
    private val otherId = Uuid.random()
    private val taken = mutableListOf<ClientNotificationType>()
    private val heard = mutableListOf<Pair<Uuid, ClientNotificationType>>()

    private inner class Recording(id: Uuid) : SocketApp(id) {
        override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
            heard += id to notification.notificationType
            return true
        }
    }

    // The socket's own handler takes drive file events, as DriveEvents does.
    private val router = SocketRouter(
        Recording(chatId), listOf(Recording(otherId)),
        socketHandlers = listOf(
            SocketHandler("drive events") { _, n -> (n.notificationType == ClientNotificationType.fileAdded).also { if (it) taken += n.notificationType } },
        ),
        label = "WS[test]",
    )

    private fun kotlinx.coroutines.test.TestScope.connection() =
        SocketConnection(backgroundScope, SecureByteArray(ByteArray(16)), sendCommand = {}, chain = DispatchChain()) { _, _ -> }

    private fun frame(type: ClientNotificationType, vararg appIds: Uuid) =
        ClientNotificationPayload(notificationType = type, appIds = appIds.toList().ifEmpty { null })

    // odin-core sends a drive event once, naming every app that may read the file: it's written once.
    @Test
    fun aDriveEventNamingTwoAppsIsTheSocketsOnce() = runTest {
        router.route(connection(), frame(ClientNotificationType.fileAdded, chatId, otherId))

        assertEquals(listOf(ClientNotificationType.fileAdded), taken)
        assertEquals(emptyList(), heard)
    }

    // A send's result for an upload made as the added app, say: it reaches that app, not the socket's handlers.
    @Test
    fun aFrameNamingOnlyAnAddedAppIsThatAppsAlone() = runTest {
        router.route(connection(), frame(ClientNotificationType.fileAdded, otherId))

        assertEquals(emptyList(), taken)
        assertEquals(listOf(otherId to ClientNotificationType.fileAdded), heard)
    }

    @Test
    fun whatTheSocketDoesntTakeGoesToTheAppsItNames() = runTest {
        router.route(connection(), frame(ClientNotificationType.pendingEnrollmentsAwaiting, otherId))
        router.route(connection(), frame(ClientNotificationType.pendingEnrollmentsAwaiting))

        assertEquals(
            listOf(otherId to ClientNotificationType.pendingEnrollmentsAwaiting, chatId to ClientNotificationType.pendingEnrollmentsAwaiting),
            heard,
        )
    }
}
