package id.homebase.core.contacts

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BlockUserViewModelTest {
    private val sam = OdinId("sam.homebase.id")
    private val kim = OdinId("kim.homebase.id")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val blockCalls = Collections.synchronizedList(mutableListOf<String>())
    private val answer = CompletableDeferred<HttpStatusCode>()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private lateinit var connections: ConnectionService

    private fun viewModel(): BlockUserViewModel {
        val credentials = CredentialsManager().apply {
            runBlocking { setActiveCredentials(ApiCredentials.create(OdinId("self.homebase.id"), "token", SecureByteArray(ByteArray(16)))) }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) }
        val http = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val json = headersOf("Content-Type", "application/json")
            when {
                path.endsWith("/connections/block") -> {
                    blockCalls += path
                    val status = answer.await()
                    if (status == HttpStatusCode.OK) respond("true", status, json) else respondError(status)
                }
                path.endsWith("/circles/with-members") -> respond("[]", HttpStatusCode.OK, json)
                else -> respond("""{"results":[]}""", HttpStatusCode.OK, json)
            }
        })
        connections = ConnectionService(
            ConnectionNetworkProvider(http, credentials), EventBus(), scope,
            ConnectionCacheRepository(DatabaseManager({ driver }), credentials), appOf = { null }, isOnline = { true },
        )
        return BlockUserViewModel(connections)
    }

    private suspend fun BlockUserViewModel.outcomeOf(status: HttpStatusCode): BlockUserEvent = withTimeout(5_000) {
        val outcome = scope.async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { events.first() }
        confirm()
        answer.complete(status)
        outcome.await().also { uiState.first { state -> !state.busy } }
    }

    @Test
    fun nobodyIsBlockedUntilItIsConfirmed() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        assertEquals(sam, viewModel.uiState.value.asking)
        viewModel.cancel()
        viewModel.confirm()
        assertEquals(BlockUserUiState(), viewModel.uiState.value)
        assertTrue(blockCalls.isEmpty())
    }

    @Test
    fun confirmingBlocksOnTheServerAndSaysSo() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        assertEquals(BlockUserEvent.Blocked(sam), viewModel.outcomeOf(HttpStatusCode.OK))
        assertEquals(1, blockCalls.size)
        assertEquals(BlockUserUiState(), viewModel.uiState.value)
    }

    @Test
    fun someoneWeAreNotConnectedToReadsAsBlockedAtOnce() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        viewModel.outcomeOf(HttpStatusCode.OK)
        assertEquals(ConnectionStatus.Blocked, connections.get(sam)?.status)
    }

    @Test
    fun weAreNeverBlockedOurselves() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(OdinId("self.homebase.id"))
        assertIs<BlockUserEvent.Failed>(viewModel.outcomeOf(HttpStatusCode.OK))
        assertTrue(blockCalls.isEmpty())
    }

    @Test
    fun anOutcomeNobodyWatchedYetIsStillShown() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        viewModel.confirm()
        answer.complete(HttpStatusCode.OK)
        withTimeout(5_000) { viewModel.uiState.first { !it.busy } }
        assertEquals(BlockUserEvent.Blocked(sam), withTimeout(5_000) { viewModel.events.first() })
    }

    @Test
    fun aRefusedBlockSaysWhyAndClosesTheQuestion() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        assertIs<BlockUserEvent.Failed>(viewModel.outcomeOf(HttpStatusCode.Forbidden))
        assertEquals(BlockUserUiState(), viewModel.uiState.value)
    }

    @Test
    fun whileItBlocksNothingStartsItAgainOrChangesWho() = runBlocking {
        val viewModel = viewModel()
        viewModel.ask(sam)
        viewModel.confirm()
        viewModel.confirm()
        viewModel.ask(kim)
        viewModel.cancel()
        assertEquals(BlockUserUiState(asking = sam, busy = true), viewModel.uiState.value)
        answer.complete(HttpStatusCode.OK)
        withTimeout(5_000) { viewModel.uiState.first { !it.busy } }
        assertEquals(1, blockCalls.size)
    }
}
