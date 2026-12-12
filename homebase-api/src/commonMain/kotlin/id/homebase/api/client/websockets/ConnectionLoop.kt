package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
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

/**
 * Connects, and each time a connection ends or an attempt fails, waits out a backoff and connects again, until
 * stopped. The client's only way back: a connection found dead is hung up, and this loop goes on.
 */
internal class ConnectionLoop(
    private val scope: CoroutineScope,
    private val label: String,
    // True once the server answered, which resets the backoff.
    private val connect: suspend () -> Boolean,
    private val onAttempt: () -> Unit,
    private val onEnd: () -> Unit,
    private val onError: (Exception) -> Unit,
    private val maxDelayMs: () -> Long,
    private val withJitter: (Long) -> Long = { it + (-(it / 5)..(it / 5)).random() },
) {
    @Volatile
    private var stopped = false

    @Volatile
    private var loop: Job? = null

    @Volatile
    private var attempt: Job? = null

    @Volatile
    private var sleep: Job? = null

    @Volatile
    private var delayMs = FIRST_DELAY_MS

    // The attempt hangUp() ended, and whether the server had answered it.
    @Volatile
    private var hungUp: Pair<Job, Boolean>? = null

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
        var connecting: Job? = null
        return try {
            supervisorScope {
                val started = async { connect() }
                connecting = started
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
            hungUp?.takeIf { it.first === connecting }?.second ?: run {
                Logger.w(e, tag = "WebSocket") { "$label attempt cancelled: ${e.message}" }
                false
            }
        } catch (e: Exception) {
            onError(e)
            Logger.e(throwable = e, tag = "WebSocket") { "$label connect loop caught exception: ${e.message}" }
            false
        }
    }

    /** Ends the current connection; the loop connects again after its backoff, from the first if [answered]. */
    fun hangUp(answered: Boolean) {
        val connecting = attempt ?: return
        hungUp = connecting to answered
        connecting.cancel()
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
    }
}
