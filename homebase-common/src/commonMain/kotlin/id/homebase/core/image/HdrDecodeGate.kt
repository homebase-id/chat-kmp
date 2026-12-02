package id.homebase.core.image

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun hasHdrHeadroom(headroom: Float): Boolean = headroom > 1f

// An ImageIO decode can't be cancelled, so a page that has gone must never start one.
internal class OneAtATime {
    private val permit = Semaphore(1)

    suspend fun <T> run(block: suspend () -> T): T = permit.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }
}
