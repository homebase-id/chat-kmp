package id.homebase.api.client.websockets

import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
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
    private val locationToken = "bG9jYXRpb24tdG9rZW4="
    private val locationSession = AppSession(HomebaseApp("location", Uuid.random()))
    private val drives = listOf(TargetDrive(Uuid.random(), Uuid.random()), TargetDrive(Uuid.random(), Uuid.random()))
    private val chatId = Uuid.random()
    private val ownAddressed = mutableListOf<ClientNotificationType>()
    private var ownCancels = false
    private val own = object : SocketApp(chatId, allDrives = drives) {
        // Takes fileAdded as consumed, standing in for whatever handles a frame on the socket.
        override suspend fun addressed(connection: SocketConnection, notification: ClientNotificationPayload): Boolean {
            ownAddressed += notification.notificationType
            if (ownCancels) throw CancellationException("Chat's send, cancelled")
            return notification.notificationType == ClientNotificationType.fileAdded || super.addressed(connection, notification)
        }
    }
    private val locationDrive = TargetDrive(Uuid.random(), Uuid.random())

    // What Location's own token gets from the server when a refusal is checked.
    private var authStatus = HttpStatusCode.InternalServerError
    private var authChecks = 0
    private val locationHttp = HttpClient(MockEngine { authChecks++; respondError(authStatus) })
    private val location = SocketApp(
        AppClient(locationSession, locationHttp, FakeFileOperationsProvider(), DriveFileProviderCached(locationHttp, locationSession.credentials, FakeFileOperationsProvider())),
        listOf(locationDrive),
    )
    // No socket handlers: what the socket takes itself is SocketRouterTest's, DriveEventsTest's and IdentityEventsTest's.
    // What a sync of the added apps' drives would wait on, and the drives asked for with none waiting.
    private var appsAnswered: Deferred<Unit> = CompletableDeferred(Unit)
    private val syncedNow = mutableListOf<Uuid>()
    private val apps = SocketRouter(
        own, listOf(location), socketHandlers = emptyList(), label = "WS[test]", holds = { appsAnswered = it }, syncNow = { syncedNow += it },
    )

    @AfterTest
    fun closeHttp() = locationHttp.close()

    private suspend fun signInLocation(token: String = locationToken) = locationSession.show(
        AppSignIns(OdinId("frodo.test"), mapOf("location" to AppSignIn(token, Base64.encode(appSecret), Base64.encode(ByteArray(32))))),
    )
    private val chain = DispatchChain()

    // How many commands had gone out when the client was told it's connected; null when it never was.
    private var connectedAfter: Int? = null
    private var aliveAfter: Int? = null
    private var appsWaitedForAtConnect: Boolean? = null
    private var onSend: (SocketConnection?) -> Unit = {}

    // advanceUntilIdle leaves backgroundScope's work, where the connections live, alone.
    private fun TestScope.settle() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    // On wasm the proof's AES runs in WebCrypto, which completes in real time, not on the test's clock.
    private suspend fun TestScope.settleUntilSent(command: String, times: Int = 1) =
        settleUntil { sent.count { it.command == command } >= times }

    private suspend fun TestScope.settleUntil(done: () -> Boolean) {
        repeat(500) {
            settle()
            if (done()) return
            withContext(Dispatchers.Default) { delay(10) }
        }
    }

    private suspend fun TestScope.handshaken(addsAppTokens: Boolean = true): SocketConnection {
        val c = connection()
        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = addsAppTokens))
        runCurrent()
        return c
    }

    private suspend fun TestScope.answerFor(c: SocketConnection, vararg results: AddedAppResult) {
        c.receive(notification(ClientNotificationType.appTokensAdded, apps = results.toList()))
        runCurrent()
    }

    private fun TestScope.connection(slowFirst: Long = 0): SocketConnection {
        var self: SocketConnection? = null
        return SocketConnection(backgroundScope, SecureByteArray(ByteArray(16)), sendCommand = { sent += it; onSend(self) }, chain = chain) { on, n ->
            if (dispatched.isEmpty() && slowFirst > 0) delay(slowFirst)
            dispatched += n.notificationType
            when (n.notificationType) {
                ClientNotificationType.deviceHandshakeSuccess ->
                    on.handshakeAnswered(n, apps, socketToken, alive = { aliveAfter = sent.size }) {
                        connectedAfter = sent.size
                        appsWaitedForAtConnect = !appsAnswered.isCompleted
                    }
                ClientNotificationType.statisticsChanged -> throw CancellationException("a handler's own")
                ClientNotificationType.error -> apps.errored(on)
                ClientNotificationType.appTokensAdded -> apps.added(on, n.apps)
                ClientNotificationType.liveRelay, ClientNotificationType.pendingEnrollmentsAwaiting -> apps.route(on, n)
                ClientNotificationType.inboxItemReceived -> on.command("processInbox", "{}")
                else -> Unit
            }
        }.also { self = it }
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

    private fun anAnswerIsntHeldForTheBurst(answer: ClientNotificationType) = runTest {
        connection().receive(notification(answer))
        runCurrent()

        assertEquals(listOf(answer), dispatched)
    }

    @Test
    fun theHandshakeAnswerIsntHeldForTheBurst() = anAnswerIsntHeldForTheBurst(ClientNotificationType.deviceHandshakeSuccess)

    @Test
    fun theAppsAddedAnswerIsntHeldForTheBurst() = anAnswerIsntHeldForTheBurst(ClientNotificationType.appTokensAdded)

    @Test
    fun aServerErrorIsntHeldForTheBurst() = anAnswerIsntHeldForTheBurst(ClientNotificationType.error)

    @Test
    fun anAnswerIsDispatchedWithWhatWasHeldBeforeItInTheOrderOfArrival() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.fileAdded))
        advanceTimeBy(150)
        c.receive(notification(ClientNotificationType.fileModified))
        c.receive(notification(ClientNotificationType.appTokensAdded))
        runCurrent()
        assertEquals(listOf(ClientNotificationType.fileAdded, ClientNotificationType.fileModified, ClientNotificationType.appTokensAdded), dispatched)

        advanceTimeBy(250)
        runCurrent()
        assertEquals(3, dispatched.size, "what went with the answer isn't dispatched again when its burst time is up")
    }

    @Test
    fun anAnswerIsDispatchedThoughItsReaderIsCancelledOnceItIsRead() = runTest {
        val c = connection()
        launch {
            c.receive(notification(ClientNotificationType.fileAdded))
            c.receive(notification(ClientNotificationType.appTokensAdded))
            cancel()
        }
        runCurrent()

        assertEquals(listOf(ClientNotificationType.fileAdded, ClientNotificationType.appTokensAdded), dispatched)
    }

    @Test
    fun anAnswerIsntHeldForTheBurstOfANotificationReadRightBehindIt() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.appTokensAdded))
        c.receive(notification(ClientNotificationType.fileAdded))
        runCurrent()

        assertEquals(listOf(ClientNotificationType.appTokensAdded, ClientNotificationType.fileAdded), dispatched)
    }

    @Test
    fun anAnswerStaysAfterABatchStillBeingHandled() = runTest {
        val c = connection(slowFirst = 5_000)
        c.receive(notification(ClientNotificationType.fileAdded))
        advanceTimeBy(1_000)
        c.receive(notification(ClientNotificationType.appTokensAdded))
        runCurrent()
        assertTrue(dispatched.isEmpty())

        advanceTimeBy(4_200)
        runCurrent()
        assertEquals(listOf(ClientNotificationType.fileAdded, ClientNotificationType.appTokensAdded), dispatched)
    }

    @Test
    fun aNotificationAfterAnAnswerStillWaitsForTheBurst() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.appTokensAdded))
        runCurrent()
        c.receive(notification(ClientNotificationType.fileAdded))
        advanceTimeBy(199)
        runCurrent()
        assertEquals(listOf(ClientNotificationType.appTokensAdded), dispatched)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(ClientNotificationType.appTokensAdded, ClientNotificationType.fileAdded), dispatched)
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
        assertEquals(null, connectedAfter, "nor marks the client connected")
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
        signInLocation()
        val c = connection()
        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")

        val add = sent.single { it.command == "addAppTokens" }
        assertEquals("addAppTokens", add.command)
        val app = OdinSystemSerializer.deserialize<AddAppTokensRequest>(add.data).apps.single()
        assertEquals(locationToken, app.token)
        assertEquals(listOf(locationDrive), app.drives)
        assertEquals(clientAuthenticationTokenId(socketToken).toString(), AesCbc.decrypt(app.sharedSecretProof.data.bytes, appSecret, app.sharedSecretProof.iv.bytes).decodeToString())
    }

    @Test
    fun noAppsAreAddedToAnOlderServerOrWhenNoneIsSignedIn() = runTest {
        signInLocation()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = false))
        settle()
        assertTrue(sent.none { it.command == "addAppTokens" }, "an older server, with Location signed in")

        locationSession.show(null)
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settle()
        assertTrue(sent.none { it.command == "addAppTokens" }, "nobody else signed in")
    }

    @Test
    fun aHandshakeCatchesUpThenConnectsThenAddsTheApps() = runTest {
        signInLocation()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")

        assertEquals(listOf("processInbox", "processInbox", "processEnrollments", "addAppTokens"), sent.map { it.command })
        assertEquals(drives, sent.take(2).map { OdinSystemSerializer.deserialize<ProcessInboxPayload>(it.data).targetDrive })
        assertEquals(3, connectedAfter, "connected once the catch-up is out, so the sync it starts finds the backlog")
        assertEquals(0, aliveAfter, "pinging from before the catch-up, so a send stalling on a dying socket is caught")
    }

    @Test
    fun aConnectionThatDropsDuringTheCatchUpIsNeverMarkedConnected() = runTest {
        onSend = { it?.close() }
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settle()

        assertEquals(listOf("processInbox"), sent.map { it.command })
        assertEquals(null, connectedAfter)
    }

    @Test
    fun aHandlersOwnCancellationDoesntDropTheRestOfItsBatch() = runTest {
        val c = connection()
        c.receive(notification(ClientNotificationType.statisticsChanged))
        c.receive(notification(ClientNotificationType.fileAdded))
        settle()

        assertEquals(listOf(ClientNotificationType.statisticsChanged, ClientNotificationType.fileAdded), dispatched)
    }

    @Test
    fun anOldConnectionsBatchIsHandledBeforeANewOnes() = runTest {
        val old = connection(slowFirst = 5_000)
        old.receive(notification(ClientNotificationType.fileModified))
        advanceTimeBy(1_000)
        old.close()
        connection().receive(notification(ClientNotificationType.fileAdded))
        settle()

        assertEquals(listOf(ClientNotificationType.fileModified, ClientNotificationType.fileAdded), dispatched)
    }

    @Test
    fun whatAConnectionHeldWhenItClosedIsHandledBeforeANewOnesAnswer() = runTest {
        val old = connection()
        old.receive(notification(ClientNotificationType.fileModified))
        old.close()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess))
        runCurrent()

        assertEquals(listOf(ClientNotificationType.fileModified, ClientNotificationType.deviceHandshakeSuccess), dispatched)
    }

    @Test
    fun whatAClosedConnectionReadsIsHandledBeforeANewOnesAnswer() = runTest {
        val old = connection()
        old.close()
        runCurrent()
        old.receive(notification(ClientNotificationType.fileModified))
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess))
        runCurrent()

        assertEquals(listOf(ClientNotificationType.fileModified, ClientNotificationType.deviceHandshakeSuccess), dispatched)
    }

    // Adds Location on a fresh connection and answers with [results]; returns the connection, with what was sent before cleared.
    private suspend fun TestScope.withAppsAdded(vararg results: AddedAppResult): SocketConnection {
        signInLocation()
        val c = connection()
        c.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")
        sent.clear()
        c.receive(notification(ClientNotificationType.appTokensAdded, apps = results.toList()))
        settle()
        return c
    }

    @Test
    fun eachAddedAppCatchesUpAsItselfAndARefusedOneDoesnt() = runTest {
        val locationId = locationSession.app.id
        val driveId = Uuid.random()
        withAppsAdded(AddedAppResult(locationId), AddedAppResult(null, "the token was refused"), AddedAppResult(driveId))

        assertEquals(listOf("processInbox", "processEnrollments", "processEnrollments"), sent.map { it.command })
        assertEquals(listOf(locationId, locationId, driveId), sent.map { it.appId }, "Location's own drive's inbox, as Location")
    }

    @Test
    fun aRefusedTokenSignsItsAppOut() = runTest {
        authStatus = HttpStatusCode.Unauthorized
        withAppsAdded(AddedAppResult(null, "the token was refused"))
        settleUntil { !locationSession.signedIn }

        assertFalse(locationSession.signedIn)
    }

    // As when the server couldn't check the token now: the check fails, but not with a 401.
    @Test
    fun aSignInTheServerStillTakesIsKept() = runTest {
        withAppsAdded(AddedAppResult(null, "the token could not be checked now; try again"))
        settleUntil { authChecks > 0 }
        settle()

        assertEquals(1, authChecks)
        assertTrue(locationSession.signedIn)
    }

    @Test
    fun anAddedAppsSignInIsntChecked() = runTest {
        authStatus = HttpStatusCode.Unauthorized
        withAppsAdded(AddedAppResult(locationSession.app.id))
        // A check, had one started, answers in real time.
        settleUntil { authChecks > 0 }

        assertEquals(0, authChecks)
        assertTrue(locationSession.signedIn)
    }

    @Test
    fun anAppTheServerTakesOffTheSocketIsSignedOutWhenRefused() = runTest {
        authStatus = HttpStatusCode.Unauthorized
        val c = withAppsAdded(AddedAppResult(locationSession.app.id))
        apps.route(c, ClientNotificationPayload(ClientNotificationType.appGrantsChanged, data = """{"appId":"${locationSession.app.id}","removed":true}""", appIds = listOf(locationSession.app.id)))
        settleUntil { !locationSession.signedIn }

        assertFalse(locationSession.signedIn)
    }

    @Test
    fun anAppTakenOffWhoseSignInStillHoldsKeepsIt() = runTest {
        val c = withAppsAdded(AddedAppResult(locationSession.app.id))
        apps.route(c, ClientNotificationPayload(ClientNotificationType.appGrantsChanged, data = """{"removed":true}""", appIds = listOf(locationSession.app.id)))
        settleUntil { authChecks > 0 }
        settle()

        assertTrue(locationSession.signedIn)
    }

    @Test
    fun aNewConnectionAddsTheSameSignInAgain() = runTest {
        withAppsAdded(AddedAppResult(Uuid.random())).close()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")

        assertEquals(1, sent.count { it.command == "addAppTokens" }, "the same sign-in is added again on a new connection")
    }

    @Test
    fun whatTheServerAddressesGoesToTheAppItNames() = runTest {
        val locationId = locationSession.app.id
        val c = withAppsAdded(AddedAppResult(locationId))
        sent.clear()
        c.receive(notification(ClientNotificationType.pendingEnrollmentsAwaiting, appIds = listOf(locationId)))
        c.receive(notification(ClientNotificationType.pendingEnrollmentsAwaiting, appIds = listOf(chatId)))
        c.receive(notification(ClientNotificationType.pendingEnrollmentsAwaiting))
        settle()

        assertEquals(listOf(locationId, chatId, chatId), sent.map { it.appId })
    }

    @Test
    fun aRelayForAnAddedAppNeverReachesTheSocketsOwn() = runTest {
        val locationId = locationSession.app.id
        val c = withAppsAdded(AddedAppResult(locationId))
        c.receive(notification(ClientNotificationType.liveRelay, appIds = listOf(locationId)))
        c.receive(notification(ClientNotificationType.liveRelay, appIds = listOf(chatId, locationId)))
        c.receive(notification(ClientNotificationType.liveRelay))
        settle()

        assertEquals(2, ownAddressed.count { it == ClientNotificationType.liveRelay }, "Chat's own: named, or nobody named")
    }

    @Test
    fun aClosedConnectionsAddDoesntStopTheNextOnesAdd() = runTest {
        signInLocation()
        val first = connection()
        first.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        val next = connection()
        next.receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        // The first connection's add finishes after the next one's handshake, then the first closes.
        settleUntilSent("addAppTokens", times = 2)
        first.close()

        assertEquals(2, sent.count { it.command == "addAppTokens" }, "each connection adds the sign-in")
    }

    @Test
    fun aRefusedAppIsTriedAgainWithTheSameSignIn() = runTest {
        withAppsAdded(AddedAppResult(Uuid.random(), "the token was refused"))
        // The same token, stored again: the credentials emit.
        locationSession.show(
            AppSignIns(OdinId("frodo.test"), mapOf("location" to AppSignIn(locationToken, Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(32))))),
        )
        settleUntilSent("addAppTokens")

        assertEquals(1, sent.count { it.command == "addAppTokens" })
    }

    @Test
    fun theSameTokenAgainIsntAddedTwice() = runTest {
        signInLocation()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")
        locationSession.show(
            AppSignIns(OdinId("frodo.test"), mapOf("location" to AppSignIn(locationToken, Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(32))))),
        )
        settle()
        // A new token after it: once that's out, the same token's turn has passed.
        signInLocation(token = "bmV3LWxvY2F0aW9uLXRva2Vu")
        settleUntil { addedTokens().lastOrNull() == "bmV3LWxvY2F0aW9uLXRva2Vu" }

        assertEquals(listOf(locationToken, "bmV3LWxvY2F0aW9uLXRva2Vu"), addedTokens())
    }

    private fun addedTokens() =
        sent.filter { it.command == "addAppTokens" }.map { OdinSystemSerializer.deserialize<AddAppTokensRequest>(it.data).apps.single().token }

    @Test
    fun aDriveEventForAnAddedAppIsntHandledAsTheSocketsOwn() = runTest {
        val locationId = locationSession.app.id
        val c = withAppsAdded(AddedAppResult(locationId))
        apps.route(c, notification(ClientNotificationType.fileAdded, appIds = listOf(locationId)))
        apps.route(c, notification(ClientNotificationType.fileAdded, appIds = listOf(chatId, locationId)))
        apps.route(c, notification(ClientNotificationType.inboxItemReceived, appIds = listOf(locationId)))

        assertEquals(listOf(ClientNotificationType.fileAdded), ownAddressed, "only the event that names Chat reaches Chat")
    }

    @Test
    fun oneAppsOwnCancellationDoesntKeepAFrameFromTheNext() = runTest {
        val locationId = locationSession.app.id
        val c = withAppsAdded(AddedAppResult(locationId))
        sent.clear()
        ownCancels = true
        apps.route(c, notification(ClientNotificationType.pendingEnrollmentsAwaiting, appIds = listOf(chatId, locationId)))

        assertEquals(listOf(locationId), sent.map { it.appId })
    }

    @Test
    fun anInboxArrivalSendsNothing() = runTest {
        val locationId = locationSession.app.id
        val c = withAppsAdded(AddedAppResult(locationId))
        sent.clear()
        apps.route(c, notification(ClientNotificationType.inboxItemReceived, appIds = listOf(chatId, locationId)))
        apps.route(c, notification(ClientNotificationType.inboxItemReceived))
        settle()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun aSignInThatChangesLaterIsAddedAgain() = runTest {
        signInLocation()
        connection().receive(notification(ClientNotificationType.deviceHandshakeSuccess, addsAppTokens = true))
        settleUntilSent("addAppTokens")
        signInLocation(token = "bmV3LWxvY2F0aW9uLXRva2Vu")
        settleUntilSent("addAppTokens", times = 2)

        assertEquals(listOf(locationToken, "bmV3LWxvY2F0aW9uLXRva2Vu"), addedTokens())
    }

    // Listen first: what asks for the added apps' drives waits on [appsAnswered].
    @Test
    fun theAddedAppsAreWaitedForUntilTheServerHasAnswered() = runTest {
        signInLocation()
        val c = handshaken()
        assertEquals(true, appsWaitedForAtConnect, "from before the client hears it's connected, as its sync starts then")
        assertFalse(appsAnswered.isCompleted)

        answerFor(c, AddedAppResult(locationSession.app.id))

        assertTrue(appsAnswered.isCompleted)
        assertEquals(emptyList(), syncedNow, "the sync that waited asks for the drives")
    }

    @Test
    fun aRefusalIsAnAnswerToo() = runTest {
        signInLocation()
        val c = handshaken()
        answerFor(c, AddedAppResult(null, "the token could not be checked now; try again"))

        assertTrue(appsAnswered.isCompleted)
        assertEquals(emptyList(), syncedNow)
    }

    @Test
    fun nothingWaitsWhenNoAppIsSignedInOrOnAnOlderServer() = runTest {
        handshaken()
        assertTrue(appsAnswered.isCompleted, "nobody signed in: the server is sent nothing to answer")

        signInLocation()
        handshaken(addsAppTokens = false)
        assertTrue(appsAnswered.isCompleted, "an older server adds no apps")
    }

    // As when the server can't read the add: it says so and sends no other answer.
    @Test
    fun aServerErrorIsAllTheAnswerTheAddMayGet() = runTest {
        signInLocation()
        val c = handshaken()
        c.receive(notification(ClientNotificationType.error))
        runCurrent()

        assertTrue(appsAnswered.isCompleted)
    }

    @Test
    fun anAppTheServerTookOffIsCaughtUpWhenItIsAddedAgain() = runTest {
        val locationId = locationSession.app.id
        signInLocation()
        val c = handshaken()
        answerFor(c, AddedAppResult(locationId))
        apps.route(c, ClientNotificationPayload(ClientNotificationType.appGrantsChanged, data = """{"removed":true}""", appIds = listOf(locationId)))
        answerFor(c, AddedAppResult(locationId))
        assertEquals(listOf(locationDrive.alias), syncedNow, "off the socket in between: it heard nothing then")

        answerFor(c, AddedAppResult(locationId, "the token was refused"))
        answerFor(c, AddedAppResult(locationId))
        assertEquals(listOf(locationDrive.alias, locationDrive.alias), syncedNow, "a refusal takes it off too")
    }

    @Test
    fun aConnectionThatClosesIsWaitedForNoLonger() = runTest {
        signInLocation()
        val c = handshaken()
        assertFalse(appsAnswered.isCompleted)
        c.close()
        runCurrent()

        assertTrue(appsAnswered.isCompleted)
    }

    @Test
    fun anAnswerThatDoesntComeIsWaitedForUntilItsDeadlineAndCaughtUpWhenItDoes() = runTest {
        signInLocation()
        val c = handshaken()
        advanceTimeBy(SERVER_ANSWER_DEADLINE_MS - 500)
        runCurrent()
        assertFalse(appsAnswered.isCompleted)

        advanceTimeBy(500)
        runCurrent()
        assertTrue(appsAnswered.isCompleted, "past it the drives sync without the answer")

        answerFor(c, AddedAppResult(locationSession.app.id))
        assertEquals(listOf(locationDrive.alias), syncedNow, "listening only now: asked for again")
    }

    @Test
    fun anAppThatSignsInLaterHasItsDrivesAskedForOnceItIsAdded() = runTest {
        val c = handshaken()
        signInLocation()
        settleUntilSent("addAppTokens")
        assertEquals(emptyList(), syncedNow, "not before the server has it")

        answerFor(c, AddedAppResult(locationSession.app.id))
        assertEquals(listOf(locationDrive.alias), syncedNow)

        // The same app answered for again, as after its sign-in changed: it was listening all along.
        answerFor(c, AddedAppResult(locationSession.app.id))
        assertEquals(listOf(locationDrive.alias), syncedNow)
    }

    @Test
    fun aNewConnectionWaitsForItsOwnAnswer() = runTest {
        signInLocation()
        val old = handshaken()
        answerFor(old, AddedAppResult(locationSession.app.id))
        old.close()

        val new = handshaken()
        assertFalse(appsAnswered.isCompleted)

        // The old connection's answer, late: not this one's.
        answerFor(old, AddedAppResult(locationSession.app.id))
        assertFalse(appsAnswered.isCompleted)

        answerFor(new, AddedAppResult(locationSession.app.id))
        assertTrue(appsAnswered.isCompleted)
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
