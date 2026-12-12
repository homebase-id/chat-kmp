package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Clock

class WebSocketPingSupervisor(
    private val scope: CoroutineScope,
    private val sendPing: suspend () -> Unit,
    private val onOnline: suspend () -> Unit,
    private val onOffline: suspend () -> Unit,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {

    companion object {
        private const val PONG_TIMEOUT_MS = 10_000L
        private const val RETRY_DELAY_MS = 2_000L
        private const val OFFLINE_PING_INTERVAL_MS = 10_000L

        private const val PONG_TIMEOUT_BACKGROUND_MS = 60_000L
        private const val OFFLINE_PING_INTERVAL_BACKGROUND_MS = 60_000L
    }

    @Volatile
    var isInForeground: Boolean = true

    @Volatile
    private var lastPongAt: Long = 0L

    @Volatile
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return

        lastPongAt = nowMs()

        job = scope.launch {
            while (true) {
                launch { sendPingSafely() }

                val pongTimeout = if (isInForeground) PONG_TIMEOUT_MS else PONG_TIMEOUT_BACKGROUND_MS
                delay(pongTimeout)

                if (isPongFresh()) continue

                delay(RETRY_DELAY_MS)
                launch { sendPingSafely() }

                delay(RETRY_DELAY_MS)

                if (!isPongFresh()) {
                    onOffline()

                    // fallback mode
                    while (true) {
                        val offlineInterval = if (isInForeground) OFFLINE_PING_INTERVAL_MS else OFFLINE_PING_INTERVAL_BACKGROUND_MS
                        delay(offlineInterval)
                        launch { sendPingSafely() }

                        if (isPongFresh()) {
                            onOnline()
                            break
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun notifyPongReceived() {
        lastPongAt = nowMs()
    }

    private fun isPongFresh(): Boolean {
        val timeout = if (isInForeground) PONG_TIMEOUT_MS else PONG_TIMEOUT_BACKGROUND_MS
        return nowMs() - lastPongAt <= timeout
    }

    // A failed ping is a missing pong, which the checks act on; thrown, it would end the supervisor.
    private suspend fun sendPingSafely() {
        try {
            sendPing()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "WebSocket") { "ping failed: ${e.message}" }
        }
    }

        fun notifySessionReconnected() {
        lastPongAt = nowMs()
    }
}
