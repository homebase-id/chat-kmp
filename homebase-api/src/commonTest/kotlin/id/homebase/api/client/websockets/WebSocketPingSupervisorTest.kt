package id.homebase.api.client.websockets

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WebSocketPingSupervisorTest {
    // A half-dead socket: the send never returns, and no pong comes.
    @Test
    fun aPingStuckInItsSendStillTakesTheConnectionOffline() = runTest {
        var offline = 0
        val supervisor = WebSocketPingSupervisor(
            scope = backgroundScope,
            sendPing = { awaitCancellation() },
            onOnline = {},
            onOffline = { offline++ },
            nowMs = { testScheduler.currentTime },
        )

        supervisor.start()
        advanceTimeBy(23_999)
        assertEquals(0, offline)

        // Two pong timeouts (the first check, at exactly the timeout, is still fresh), then two retry waits.
        advanceTimeBy(2)
        assertEquals(1, offline)
        supervisor.stop()
    }
}
