package id.homebase.core.startup

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/**
 * Foreground work nothing waits for: each job runs once its delay has passed, one at a time, off the main thread, so
 * it never competes with the first screens. Jobs still waiting are dropped when the app leaves the foreground.
 */
class DeferredForegroundWork(dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val oneAtATime = Mutex()

    fun after(delay: Duration, name: String, job: suspend () -> Unit) {
        scope.launch {
            delay(delay)
            oneAtATime.withLock {
                try {
                    job()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = TAG, throwable = e) { "$name failed" }
                }
            }
        }
    }

    fun dropPending() = scope.coroutineContext.cancelChildren()

    private companion object {
        const val TAG = "DeferredForegroundWork"
    }
}
