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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull

class ConnectionRequestServiceTest {

    private val sam = OdinId("sam.homebase.id")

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

    private inner class Harness(private val test: TestScope) {
        val bus = EventBus(replay = 2)
        var onSend: suspend () -> Unit = {}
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
                val body = when {
                    path.endsWith("/send-reviewed") -> """{"outcome":1}"""
                    path.endsWith("/with-members") -> "[]"
                    path.endsWith("/connected") ->
                        """{"results":[{"odinId":"$sam","status":"connected","created":1,"lastUpdated":1,"connectionRequestOrigin":"identityOwner","hasVerificationHash":true,"rku":false}]}"""
                    request.method == HttpMethod.Get -> """{"results":[]}"""
                    else -> "{}"
                }
                respond(body, HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            }
        }))
        private val dbm = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) } })

        // Signed out, so it never leaves virtual time for the database.
        private val cache = ConnectionCacheRepository(dbm, CredentialsManager())
        val connections = ConnectionService(ConnectionNetworkProvider(http, credentials), bus, test.backgroundScope, cache) { null }
        val requests = ConnectionRequestService(
            ConnectionRequestProvider(http, credentials), contactInfo(), connections, bus, test.backgroundScope, cache, MutableStateFlow("signed in"),
        )

        suspend fun assertEachDoneOnce() {
            val expected = listOf(
                "GET /connections/blocked", "GET /connections/circles/with-members", "GET /connections/connected",
                "GET /connections/requests", "GET /connections/requests", "POST /contacts/sync/$sam",
            )
            withContext(Dispatchers.Default) { withTimeout(10_000) { calls.first { "POST /contacts/sync/$sam" in it } } }
            // Room for one too many: advanceUntilIdle doesn't wait for the background scope.
            repeat(5) {
                withContext(Dispatchers.Default) { delay(20) }
                test.advanceTimeBy(1_000)
                test.runCurrent()
            }
            assertEquals(expected, calls.value.filter { it in expected }.sorted())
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
