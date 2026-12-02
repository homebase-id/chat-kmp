package id.homebase.core.image

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HdrDecodeGateTest {
    @Test
    fun aScreenOrDecodeWithoutHeadroomIsNotHdr() {
        assertFalse(hasHdrHeadroom(1f))
        assertFalse(hasHdrHeadroom(0f))
        assertTrue(hasHdrHeadroom(2f))
    }

    @Test
    fun decodesRunOneAtATime() = runTest {
        val gate = OneAtATime()
        val releaseFirst = CompletableDeferred<Unit>()
        val log = mutableListOf<String>()
        val first = async { gate.run { log += "first start"; releaseFirst.await(); log += "first end" } }
        val second = async { gate.run { log += "second" } }
        advanceUntilIdle()
        assertEquals(listOf("first start"), log)
        releaseFirst.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("first start", "first end", "second"), log)
    }

    @Test
    fun aDecodeWhosePageHasGoneNeverStarts() = runTest {
        val gate = OneAtATime()
        val releaseFirst = CompletableDeferred<Unit>()
        var secondRan = false
        val first = async { gate.run { releaseFirst.await() } }
        val second = async { gate.run { secondRan = true } }
        advanceUntilIdle()
        second.cancel()
        releaseFirst.complete(Unit)
        first.await()
        advanceUntilIdle()
        assertFalse(secondRan)
    }
}
