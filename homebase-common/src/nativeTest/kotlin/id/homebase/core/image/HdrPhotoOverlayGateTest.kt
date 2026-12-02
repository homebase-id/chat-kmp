package id.homebase.core.image

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HdrPhotoOverlayGateTest {
    @Test
    fun aScreenOrDecodeWithoutHeadroomIsNotHdr() {
        assertFalse(hasHdrHeadroom(1f))
        assertFalse(hasHdrHeadroom(0f))
        assertTrue(hasHdrHeadroom(2f))
    }

    @Test
    fun decodesRunOneAtATime() = runBlocking {
        val gate = OneAtATime()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val log = mutableListOf<String>()
        val first = async {
            gate.run {
                log += "first start"
                firstStarted.complete(Unit)
                runBlocking { releaseFirst.await() }
                log += "first end"
            }
        }
        firstStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { gate.run { log += "second" } }
        yield()
        assertEquals(listOf("first start"), log)
        releaseFirst.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("first start", "first end", "second"), log)
    }

    @Test
    fun aDecodeWhosePageHasGoneNeverStarts() = runBlocking {
        val gate = OneAtATime()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var secondRan = false
        val first = async { gate.run { firstStarted.complete(Unit); runBlocking { releaseFirst.await() } } }
        firstStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { gate.run { secondRan = true } }
        second.cancel()
        releaseFirst.complete(Unit)
        first.await()
        second.join()
        assertFalse(secondRan)
    }
}
