package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.time.Clock

/**
 * Connects, and each time a connection ends or an attempt fails, waits out a backoff and connects again, until
 * stopped. The client's only way back: a connection found dead is hung up, and this loop goes on.
 */
internal class ConnectionLoop(
    private val scope: CoroutineScope,
    private val label: String,
    private val connect: suspend () -> Unit,
    private val onAttempt: () -> Unit = {},
    private val onEnd: () -> Unit = {},
    private val onError: (Exception) -> Unit = {},
    private val maxDelayMs: () -> Long,
    private val withJitter: (Long) -> Long = { it + (-(it / 5)..(it / 5)).random() },
    // An Error with its throwable is a Crashlytics non-fatal, once per failed attempt.
    private val failureSeverity: Severity = Severity.Error,
    // Wall time: a monotonic clock stops while the phone sleeps, and a connection held through a sleep stayed up.
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    @Volatile
    var stopped = false
        private set

    @Volatile
    private var loop: Job? = null

    @Volatile
    private var attempt: Job? = null

    @Volatile
    private var sleep: Job? = null

    @Volatile
    private var delayMs = FIRST_DELAY_MS

    @Volatile
    private var answeredAtMs: Long? = null

    fun start() {
        val active = loop?.isActive == true
        Logger.i(tag = "WebSocket") { "$label start() (jobActive=$active)" }
        if (stopped || active) return
        loop = scope.launch {
            // If this never follows a start(), the loop was cancelled before it ran.
            Logger.i(tag = "WebSocket") { "$label connection loop dispatched" }
            while (true) {
                onAttempt()
                if (attemptOnce()) delayMs = FIRST_DELAY_MS
                onEnd()
                val wait = delayMs
                // Doubled before the wait, so a wake() during it starts over from the first.
                delayMs = (delayMs * 2).coerceAtMost(maxDelayMs())
                Logger.w(tag = "WebSocket") { "$label disconnected, retrying in ${wait}ms" }
                val nap = launch { delay(withJitter(wait)) }
                sleep = nap
                try {
                    nap.join()
                } finally {
                    sleep = null
                }
                Logger.i(tag = "WebSocket") { "$label delay completed, reconnecting" }
            }
        }
    }

    private suspend fun attemptOnce(): Boolean {
        answeredAtMs = null
        try {
            supervisorScope {
                val started = async { connect() }
                attempt = started
                try {
                    started.await()
                } finally {
                    attempt = null
                }
            }
        } catch (e: CancellationException) {
            // Only the loop's own stop ends the loop; a hang-up ends one connection.
            currentCoroutineContext().ensureActive()
            Logger.i(e, tag = "WebSocket") { "$label connection hung up or cancelled: ${e.message}" }
        } catch (e: Exception) {
            onError(e)
            if (answeredAtMs != null) {
                Logger.w(e, tag = "WebSocket") { "$label connection dropped: ${e.message}" }
            } else {
                Logger.log(failureSeverity, "WebSocket", e, "$label connect loop caught exception: ${e.message}")
            }
        }
        // A network that cuts each connection right after its handshake must not get a reconnect a second.
        return answeredAtMs?.let { nowMs() - it >= STAYED_UP_MS } == true
    }

    /** The server answered the current connection; the first call counts. */
    fun answered() {
        if (answeredAtMs == null) answeredAtMs = nowMs()
    }

    /** Ends the current connection; the loop connects again after its backoff. */
    fun hangUp() {
        attempt?.cancel()
    }

    /** Connects now, from the first backoff again. */
    fun wake() {
        if (stopped) return
        delayMs = FIRST_DELAY_MS
        sleep?.cancel()
    }

    fun stop() {
        stopped = true
        loop?.cancel()
        loop = null
    }

    private companion object {
        const val FIRST_DELAY_MS = 1_000L
        const val STAYED_UP_MS = 10_000L
    }
}
