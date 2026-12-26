package id.homebase.core.contacts

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class OnlineRefreshTest {

    private val did = mutableListOf<String>()

    private fun TestScope.refresh(scope: CoroutineScope = backgroundScope, read: suspend () -> Unit) =
        OnlineRefresh(scope, isOnline = { false }, showSaved = { did += "saved" }, refresh = {
            did += "read ${currentTime / 1000}"
            read()
            did += "done ${currentTime / 1000}"
        })

    private fun TestScope.passes(seconds: Int) {
        advanceTimeBy(seconds.seconds)
        runCurrent()
    }

    @Test
    fun aReadFinishesOnAConnectionThatComesAndGoes() = runTest {
        val refresh = refresh { delay(7.seconds) }
        refresh.connected()
        repeat(2) { passes(3); refresh.connected() }
        passes(10)

        assertEquals(listOf("saved", "read 0", "done 7", "read 7", "done 14"), did)
    }

    @Test
    fun aReadThatHangsIsGivenUpForTheNextConnection() = runTest {
        var hangs = true
        val refresh = refresh { if (hangs) awaitCancellation() }
        refresh.connected()
        passes(60)
        hangs = false
        refresh.connected()
        passes(10)

        assertEquals(listOf("saved", "read 0", "read 70", "done 70"), did)
    }

    @Test
    fun anUnexpectedErrorEndsOnlyThatRead() = runTest {
        var fails = true
        val app = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob() + CoroutineExceptionHandler { _, _ -> did += "error" })
        val refresh = refresh(app) { if (fails) throw OutOfMemoryError() }
        refresh.connected()
        passes(1)
        fails = false
        refresh.connected()
        passes(1)

        assertEquals(listOf("saved", "read 0", "error", "saved", "read 1", "done 1"), did)
    }
}
