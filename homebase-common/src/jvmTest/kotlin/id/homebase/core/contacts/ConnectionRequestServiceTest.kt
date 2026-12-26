package id.homebase.core.contacts

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.AutoConnectOutcome
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.ConnectionRequestProvider
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.client.contacts.ContactHeaderReader
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.eventbus.BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted
import id.homebase.api.client.eventbus.BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized
import id.homebase.api.client.eventbus.BackendEvent.ConnectionOnline
import id.homebase.api.client.eventbus.BackendEvent.SessionEnded
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.core.files.InMemoryFileOps
import id.homebase.core.notifications.unusedContactInfo
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class ConnectionRequestServiceTest {

    private val sam = OdinId("sam.homebase.id")
    private val merry = OdinId("merry.homebase.id")

    @Test
    fun aConnectionMadeHereSyncsThePersonOnceWithBothItsEvents() = runTest {
        val h = Harness(this)
        h.onSend = {
            h.bus.emit(ConnectionRequestFinalized(sam))
            h.bus.emit(ConnectionRequestAccepted(sam))
            delay(2_000)
        }

        assertEquals(AutoConnectOutcome.Connected, h.requests.sendReviewed(sam, null, emptyList()).outcome)

        val shown = h.connections.get(sam)
        assertEquals(ConnectionStatus.Connected, shown?.status, "shown before any refresh")
        assertNotNull(shown?.reviewedAt, "we just reviewed them, so not New")
        h.assertEachDoneOnce()
    }

    @Test
    fun aRequestApprovedLaterSyncsThePersonOnce() = runTest {
        val h = Harness(this)

        h.bus.emit(ConnectionRequestFinalized(sam))
        advanceTimeBy(200)
        runCurrent()
        h.bus.emit(ConnectionRequestAccepted(sam))

        h.assertEachDoneOnce()
    }

    @Test
    fun leavingTheScreenRightAfterAcceptingStillRefreshesAndSyncs() = runTest {
        val h = Harness(this)
        val screen = launch {
            h.requests.acceptIncomingRequest(sam)
            awaitCancellation()
        }
        h.connections.connections.first { it.map[sam]?.status == ConnectionStatus.Connected }
        screen.cancel()

        h.assertEachDoneOnce()
    }

    @Test
    fun aConnectionWhoseAnswerIsLostIsStillSynced() = runTest {
        val h = Harness(this)
        h.onSend = {
            h.bus.emit(ConnectionRequestFinalized(sam))
            delay(2_000)
            error("no answer")
        }

        assertFails { h.requests.sendReviewed(sam, null, emptyList()) }

        h.assertEachDoneOnce()
    }

    @Test
    fun signingOutDropsTheRequestsAndTheNextSignInLoadsItsOwn() = runTest {
        val h = Harness(this)
        h.pending = sam
        h.requests.start()
        h.awaitShown(sam)

        h.bus.emit(SessionEnded)
        runCurrent()

        h.assertNothingShown()
        h.pending = merry
        h.requests.start()
        h.awaitShown(merry)
    }

    @Test
    fun requestsStillBeingReadAtSignOutAreNotShown() = runTest {
        val h = Harness(this)
        h.pending = sam
        h.onRead = { delay(2_000) }
        h.requests.start()
        h.awaitCall("GET /connections/requests")

        h.bus.emit(SessionEnded)
        h.settle()

        h.assertNothingShown()
    }

    @Test
    fun requestsStillBeingSavedAtSignOutAreNotShown() = runTest {
        val h = Harness(this, cacheOn = true)
        h.pending = sam
        val saved = h.holdWrites()
        h.requests.start()
        withContext(Dispatchers.Default) { withTimeout(10_000) { h.requests.incomingRequests.first { it.isNotEmpty() } } }

        h.bus.emit(SessionEnded)
        runCurrent()
        saved.countDown()
        h.settle()

        h.assertNothingShown()
    }

    @Test
    fun aConnectionStillBeingSavedAtSignOutIsNotSynced() = runTest {
        val h = Harness(this, cacheOn = true)
        val saved = h.holdWrites()
        h.bus.emit(ConnectionRequestFinalized(sam))
        h.connections.connections.first { it.map[sam]?.status == ConnectionStatus.Connected }

        h.bus.emit(SessionEnded)
        runCurrent()
        saved.countDown()
        h.settle()

        h.assertNotCalled("POST /contacts/sync/$sam")
    }

    @Test
    fun anEarlierSignOutReplayedToANewServiceDoesNotStopItsFirstLoad() = runTest {
        val h = Harness(this, EventBus().apply { emit(SessionEnded) })
        h.pending = sam

        h.requests.start()

        h.awaitShown(sam)
    }

    /** Everything read at the start: connected, blocked, circles, and the requests both ways. */
    private val oneRead = listOf(
        "GET /connections/blocked", "GET /connections/circles/with-members", "GET /connections/connected",
        "GET /connections/requests", "GET /connections/requests",
    )

    @Test
    fun atTheStartEverythingIsReadOnceWhenTheLiveConnectionIsUp() = runTest {
        val h = Harness(this)
        h.online = false
        h.connections.start()
        h.requests.start()
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(emptyList(), h.reads())

        h.online = true
        h.bus.emit(ConnectionOnline)
        h.settle()

        assertEquals(oneRead, h.reads())
    }

    @Test
    fun withoutALiveConnectionTheStartReadsAnywayAndAgainOnceItsUp() = runTest {
        val h = Harness(this)
        h.online = false
        h.connections.start()
        h.requests.start()
        h.settle()
        advanceTimeBy(2_000)
        h.settle()
        assertEquals(oneRead, h.reads())

        h.bus.emit(ConnectionOnline)
        h.settle()

        assertEquals((oneRead + oneRead).sorted(), h.reads(), "what changed while it was down")
    }

    @Test
    fun aStartWithTheLiveConnectionAlreadyUpReadsAtOnce() = runTest {
        val h = Harness(this)
        h.connections.start()
        h.requests.start()
        h.awaitCall("GET /connections/connected")
        h.awaitCall("GET /connections/requests")
        assertEquals(0, currentTime)
    }

    @Test
    fun aReadThatHangsSinceBeforeTheConnectionIsStartedAgainOnceItsUp() = runTest {
        val h = Harness(this)
        h.pending = sam
        h.online = false
        h.onRead = { awaitCancellation() }
        h.requests.start()
        h.awaitCall("GET /connections/requests")

        h.onRead = {}
        h.online = true
        h.bus.emit(ConnectionOnline)

        h.awaitShown(sam)
    }

    @Test
    fun aReadThatHangsSinceTheLastConnectionIsStartedAgainWithTheNextOne() = runTest {
        val h = Harness(this)
        h.pending = sam
        h.onRead = { awaitCancellation() }
        h.bus.emit(ConnectionOnline)
        h.awaitCall("GET /connections/requests")

        h.onRead = {}
        h.bus.emit(ConnectionOnline)

        h.awaitShown(sam)
    }

    /** The other screens may open before Chat's list, which is what starts it. */
    @Test
    fun theLiveConnectionStartsItToo() = runTest {
        val h = Harness(this)
        h.bus.emit(ConnectionOnline)
        h.settle()
        assertEquals(oneRead, h.reads())

        h.connections.start()
        h.requests.start()
        h.settle()
        assertEquals(oneRead, h.reads())
    }

    @Test
    fun aRequestTheServerNoLongerHasIsntBroughtBackByTheCache() = runTest {
        val h = Harness(this, cacheOn = true)
        h.saveIncoming(sam)
        val saved = h.holdWrites()

        h.bus.emit(ConnectionOnline)
        h.requests.start()
        h.settle()
        saved.countDown()
        h.settle()

        assertEquals(emptyList(), h.requests.incomingRequests.value)
    }

    @Test
    fun aContactsSignInReadsTheRequestsOnlyWhenTheFirstReadIsBehindUs() = runTest {
        val h = Harness(this)
        h.online = false
        h.requests.start()
        runCurrent()
        h.contactsSignIn.value = "signed in again"
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.reads(), "the first read is still to come")

        h.bus.emit(ConnectionOnline)
        h.settle()
        val once = h.reads().filter { it.endsWith("/requests") }
        assertEquals(2, once.size)

        h.contactsSignIn.value = "and again"
        h.settle()
        assertEquals(once + once, h.reads().filter { it.endsWith("/requests") })
    }

    @Test
    fun signingOutWhileWaitingForTheLiveConnectionReadsNothing() = runTest {
        val h = Harness(this)
        h.online = false
        h.connections.start()
        h.requests.start()
        runCurrent()

        h.bus.emit(SessionEnded)
        h.settle()
        h.settle()

        assertEquals(emptyList(), h.reads())
    }

    private inner class Harness(private val test: TestScope, val bus: EventBus = EventBus(replay = 2), cacheOn: Boolean = false) {
        var onSend: suspend () -> Unit = {}
        var onRead: suspend () -> Unit = {}
        var pending: OdinId? = null
        var online = true
        val contactsSignIn = MutableStateFlow<String?>("signed in")
        private val calls = MutableStateFlow<List<String>>(emptyList())
        private val credentials = CredentialsManager().apply {
            runBlocking { setActiveCredentials(ApiCredentials.create(OdinId("frodo.homebase.id"), "token", SecureByteArray(ByteArray(16)))) }
        }
        private val http = HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(test.testScheduler)
            addHandler { request ->
                val path = request.url.encodedPath.substringAfter("/api/v2")
                calls.update { it + "${request.method.value} $path" }
                if (path.endsWith("/send-reviewed")) onSend()
                if (path.endsWith("/requests")) onRead()
                val body = when {
                    path.endsWith("/send-reviewed") -> """{"outcome":1}"""
                    path.endsWith("/with-members") -> "[]"
                    path.endsWith("/connected") ->
                        """{"results":[{"odinId":"$sam","status":"connected","created":1,"lastUpdated":1,"connectionRequestOrigin":"identityOwner","hasVerificationHash":true,"rku":false}]}"""
                    path.endsWith("/requests") -> pending?.let {
                        """{"totalPages":1,"results":[{"senderOdinId":"$it","recipient":"$it","receivedTimestampMilliseconds":1,"connectionRequestOrigin":"identityOwner","direction":"incoming"}]}"""
                    } ?: """{"totalPages":1,"results":[]}"""
                    request.method == HttpMethod.Get -> """{"results":[]}"""
                    else -> "{}"
                }
                respond(body, HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            }
        }))
        private val dbm = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) } })

        // Signed out unless [cacheOn], so it never leaves virtual time for the database.
        private val cache = ConnectionCacheRepository(dbm, if (cacheOn) credentials else CredentialsManager())
        val connections = ConnectionService(ConnectionNetworkProvider(http, credentials), bus, test.backgroundScope, cache, appOf = { null }, isOnline = { online })
        val requests = ConnectionRequestService(
            ConnectionRequestProvider(http, credentials), contactInfo(), connections, bus, test.backgroundScope, cache, contactsSignIn,
        )

        suspend fun saveIncoming(person: OdinId) = cache.persistIncomingRequests(listOf(person))

        fun reads() = calls.value.filter { it in oneRead }.sorted()

        suspend fun assertEachDoneOnce() {
            val expected = oneRead + "POST /contacts/sync/$sam"
            awaitCall("POST /contacts/sync/$sam")
            settle()
            assertEquals(expected, calls.value.filter { it in expected }.sorted())
        }

        /** Holds the database's one writer until the latch is released. */
        suspend fun holdWrites(): CountDownLatch {
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            test.backgroundScope.launch(Dispatchers.Default) { dbm.withWrite { held.countDown(); release.await(10, TimeUnit.SECONDS) } }
            withContext(Dispatchers.IO) { held.await(10, TimeUnit.SECONDS) }
            return release
        }

        fun assertNotCalled(call: String) = assertFalse(call in calls.value, "called: ${calls.value}")

        suspend fun awaitCall(call: String) {
            withContext(Dispatchers.Default) { withTimeout(10_000) { calls.first { call in it } } }
        }

        // Room for one too many: advanceUntilIdle doesn't wait for the background scope.
        suspend fun settle() = repeat(5) {
            withContext(Dispatchers.Default) { delay(20) }
            test.advanceTimeBy(1_000)
            test.runCurrent()
        }

        suspend fun awaitShown(person: OdinId) = withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                requests.incomingRequests.first { shown -> shown.map { it.senderOdinId } == listOf(person) }
                requests.outgoingRequests.first { shown -> shown.map { it.recipientOdinId } == listOf(person) }
                requests.isLoaded.first { it }
            }
        }

        fun assertNothingShown() {
            assertEquals(emptyList(), requests.incomingRequests.value)
            assertEquals(emptyList(), requests.outgoingRequests.value)
            assertFalse(requests.isLoaded.value)
        }

        // Its constructor, and its profile cache, are internal to homebase-api.
        private fun contactInfo(): ContactInfoGateway {
            val headers = ContactHeaderReader { _, _ -> null }
            val repository = ContactRepository(
                ContactsProvider(http, credentials, headers), { _, _, _ -> null }, dbm, credentials, EventBus(), test.backgroundScope,
            )
            val profiles = Class.forName("id.homebase.api.client.profile.PublicProfileProviderCached").constructors
                .single { it.parameterCount == 3 }.newInstance(http, InMemoryFileOps(), CoroutineScope(Dispatchers.Default))
            return unusedContactInfo().also { gateway ->
                mapOf("contactRepository" to { repository }, "publicProfiles" to profiles).forEach { (name, value) ->
                    ContactInfoGateway::class.java.getDeclaredField(name).apply { isAccessible = true }.set(gateway, value)
                }
            }
        }
    }
}
