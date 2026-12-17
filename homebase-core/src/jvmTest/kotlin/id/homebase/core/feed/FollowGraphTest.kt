package id.homebase.core.feed

import kotlin.coroutines.cancellation.CancellationException
import id.homebase.core.ui.screens.feed.following.FollowGraphState
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.follow.FollowProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.FEED_APP
import id.homebase.core.ui.screens.feed.following.FollowGraph
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// The graph is loaded from the UI and from Feed's sign-in at once: only the load in charge may write.
class FollowGraphTest {

    private val calls = AtomicInteger()
    private val firstStarted = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val engine = MockEngine {
        if (calls.incrementAndGet() == 1) {
            firstStarted.complete(Unit)
            release.await()
        }
        respond(
            """{"results":[{"odinId":"sam.dotyou.cloud"}]}""",
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }
    private val eventBus = EventBus()

    private fun withGraph(engine: MockEngine = this.engine, body: suspend (FollowGraph) -> Unit) = runBlocking {
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("test.example.com"), "token", SecureByteArray(ByteArray(16))))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            body(FollowGraph(FollowProvider(HttpClient(engine), credentials), eventBus, scope, AppSession(FEED_APP)))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aLoadUnderWayAtSignOutLeavesTheListsEmpty() = withGraph { graph ->
        graph.ensureLoaded()
        withTimeout(5_000) { firstStarted.await() }
        eventBus.emit(BackendEvent.SessionEnded)
        withTimeout(5_000) { graph.state.first { !it.isLoading } }
        release.complete(Unit)
        delay(200)

        assertEquals(FollowGraphState(), graph.state.value)
    }

    @Test
    fun aCallAbortedInsideALoadIsAFailureNotASpinner() = withGraph(MockEngine { throw CancellationException("aborted") }) { graph ->
        graph.ensureLoaded()
        val settled = withTimeout(5_000) { graph.state.first { !it.isLoading && it.errorMessage != null } }

        assertEquals(false, settled.isLoaded)
    }

    @Test
    fun aLoadReplacedWhileUnderWayNeitherFailsNorOverwritesTheNewOne() = withGraph { graph ->
        graph.ensureLoaded()
        withTimeout(5_000) { firstStarted.await() }
        graph.ensureLoaded(force = true)
        withTimeout(5_000) { graph.state.first { it.isLoaded } }
        release.complete(Unit)
        delay(200)

        val state = graph.state.value
        assertNull(state.errorMessage)
        assertEquals(listOf("sam.dotyou.cloud"), state.following)
        assertEquals(false, state.isLoading)
    }
}
