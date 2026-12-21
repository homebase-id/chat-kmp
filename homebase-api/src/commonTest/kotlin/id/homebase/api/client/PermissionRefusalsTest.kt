package id.homebase.api.client

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class PermissionRefusalsTest {
    private suspend fun refusals(status: HttpStatusCode, path: String = "/api/v2/profile/attributes", token: String? = "app-token"): List<BackendEvent> {
        val bus = EventBus()
        val client = HttpClient(MockEngine { respond("", status) }) { reportPermissionRefusals(bus) }
        client.get("https://me.example.com$path") { token?.let { bearerAuth(it) } }
        return bus.events.replayCache
    }

    @Test
    fun aRefusedCallIsReportedWithTheTokenThatMadeIt() = runTest {
        val refused = refusals(HttpStatusCode.Forbidden).single()
        assertEquals("app-token", (refused as BackendEvent.PermissionRefused).token)
    }

    @Test
    fun anAnsweredCallACallWithoutATokenAndTheGrantCheckItselfReportNothing() = runTest {
        assertTrue(refusals(HttpStatusCode.OK).isEmpty())
        assertTrue(refusals(HttpStatusCode.Forbidden, token = null).isEmpty())
        assertTrue(refusals(HttpStatusCode.Forbidden, path = "/api/v2/auth/context").isEmpty(), "a check refused must not start another")
    }
}
