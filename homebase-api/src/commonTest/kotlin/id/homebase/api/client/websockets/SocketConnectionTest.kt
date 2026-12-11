package id.homebase.api.client.websockets

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Frames in, commands out: one connection's batch and answers, and the other apps it carries, with no WebSocket. */
class SocketConnectionTest {
    private val sent = mutableListOf<WebsocketCommand>()
    private val dispatched = mutableListOf<ClientNotificationType>()

    // 01020304-0506-0708-090a-0b0c0d0e0f10 as .NET writes it, then the half key and the type byte.
    private val socketToken = Base64.encode(byteArrayOf(4, 3, 2, 1, 6, 5, 8, 7, 9, 10, 11, 12, 13, 14, 15, 16) + ByteArray(17))
    private val appSecret = ByteArray(16) { (it + 1).toByte() }
    private val location = ApiCredentials.create(OdinId("frodo.test"), "bG9jYXRpb24tdG9rZW4=", SecureByteArray(appSecret))
    private var signedIn = listOf(location)
    private val apps = SocketApps({ signedIn }, "WS[test]")


    // advanceUntilIdle leaves backgroundScope's work, where the connections live, alone.
    private fun TestScope.settle() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    private fun TestScope.connection(slowFirst: Long = 0) = SocketConnection(backgroundScope, sendCommand = { sent += it }) { on, n ->
        if (dispatched.isEmpty() && slowFirst > 0) delay(slowFirst)
        dispatched += n.notificationType
        when (n.notificationType) {
            ClientNotificationType.deviceHandshakeSuccess -> apps.handshaken(on, n, socketToken)
            ClientNotificationType.appTokensAdded -> apps.added(on, n.apps)
            ClientNotificationType.pendingEnrollmentsAwaiting -> apps.enrollmentsAwaiting(on, n)
            ClientNotificationType.inboxItemReceived -> on.command("processInbox", "{}")
            else -> Unit
        }
    }

    private fun notification(type: ClientNotificationType, addsAppTokens: Boolean = false, apps: List<AddedAppResult> = emptyList(), appIds: List<Uuid>? = null) =
        ClientNotificationPayload(notificationType = type, addsAppTokens = addsAppTokens, apps = apps, appIds = appIds)

    @Test
    fun notificationsAreDispatchedInOrderOnceTheBurstIsQuiet() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.fileAdded))
        advanceTimeBy(150)
        c.receive(notification(ClientNotificationType.fileModified))
        advanceTimeBy(150)
        assertTrue(dispatched.isEmpty(), "a new notification restarts the burst")

        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(ClientNotificationType.fileAdded, ClientNotificationType.fileModified), dispatched)
    }

    // An auth error, a call's signalling or a send's result happens once: what was read is still handled.
    @Test
    fun aClosedConnectionStillHandlesWhatItReadButAnswersNothing() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        c.receive(notification(ClientNotificationType.inboxItemReceived))
        c.close()
        settle()

        assertEquals(listOf(ClientNotificationType.deviceHandshakeSuccess, ClientNotificationType.inboxItemReceived), dispatched)
        assertTrue(sent.isEmpty(), "a closed connection's handshake neither adds apps nor answers")
    }

    @Test
    fun aDispatchUnderWayWhenItClosesSendsNothingMore() = runTest {
        val c = connection(slowFirst = 5_000)
        c.receive(notification(ClientNotificationType.inboxItemReceived))
        advanceTimeBy(1_000)
        c.close()
        settle()

        assertEquals(listOf(ClientNotificationType.inboxItemReceived), dispatched, "the item under way still finishes")
        assertTrue(sent.isEmpty(), "but its answer isn't sent")
        c.command("processInbox", "{}")
        assertTrue(sent.isEmpty(), "and nothing is sent on it later")
    }

    @Test
    fun aNotificationReadAfterCloseIsHandledButAnswersNothing() = runTest {
        val c = connection()
        c.close()
        c.receive(notification(ClientNotificationType.inboxItemReceived))
        settle()

        assertEquals(listOf(ClientNotificationType.inboxItemReceived), dispatched)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun theHandshakeCountsWhenReadNotWhenItsBatchIsReached() = runTest {
        val c = connection(slowFirst = 30_000)
        c.receive(notification(ClientNotificationType.fileAdded))
        advanceTimeBy(1_000)
        assertFalse(c.handshaken)

        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess))
        assertTrue(c.handshaken, "a slow earlier batch can't time out a connection the server already shook hands with")
        assertFalse(ClientNotificationType.deviceHandshakeSuccess in dispatched, "while its batch still waits")
    }

    @Test
    fun aHandshakeThatTakesAppTokensAddsEachSignedInApp() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settle()

        val add = sent.single()
        assertEquals("addAppTokens", add.command)
        val app = OdinSystemSerializer.deserialize<AddAppTokensRequest>(add.data).apps.single()
        assertEquals(location.clientAccessToken, app.token)
        assertEquals(clientAuthenticationTokenId(socketToken).toString(), AesCbc.decrypt(app.sharedSecretProof.data.bytes, appSecret, app.sharedSecretProof.iv.bytes).decodeToString())
    }

    @Test
    fun noAppsAreAddedToAnOlderServerOrWhenNoneIsSignedIn() = runTest {
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = false))
        signedIn = emptyList()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settle()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun eachAddedAppCompletesItsOwnEnrollments() = runTest {
        val first = Uuid.random()
        val second = Uuid.random()
        val c = connection()
        c.receive(
            notification(
                ClientNotificationType.appTokensAdded,
                apps = listOf(AddedAppResult(first), AddedAppResult(null, "the token was refused"), AddedAppResult(second)),
            ),
        )
        settle()

        assertEquals(listOf("processEnrollments", "processEnrollments"), sent.map { it.command })
        assertEquals(listOf(first, second), sent.map { it.appId })
    }

    @Test
    fun enrollmentsAwaitingRunAsTheAppsTheServerNamesOrAsTheSocketsOwn() = runTest {
        val circleOwner = Uuid.random()
        val c = connection()
        c.receive(notification(ClientNotificationType.pendingEnrollmentsAwaiting, appIds = listOf(circleOwner)))
        c.receive(notification(ClientNotificationType.pendingEnrollmentsAwaiting))
        settle()

        assertEquals(listOf(circleOwner, null), sent.map { it.appId })
    }

    @Test
    fun aReconnectStartsClean() = runTest {
        val old = connection(slowFirst = 5_000)
        old.receive(notification(ClientNotificationType.inboxItemReceived))
        advanceTimeBy(1_000)
        old.close()

        val new = connection()
        new.receive(notification(ClientNotificationType.inboxItemReceived))
        settle()

        assertEquals(1, sent.size, "only the new connection's answer")
    }
}
