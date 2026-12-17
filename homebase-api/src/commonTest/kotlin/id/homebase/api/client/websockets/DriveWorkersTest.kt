package id.homebase.api.client.websockets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.uuid.Uuid

class DriveWorkersTest {
    private class Worker(val drive: Uuid)

    private val cancelled = mutableListOf<Worker>()
    private val workers = DriveWorkers<Worker> { cancelled += it }

    @Test
    fun aDrivesWorkerIsMadeOnceAndKept() {
        val drive = Uuid.random()
        var made = 0

        val first = workers.of(drive) { made++; Worker(drive) }
        val again = workers.of(drive) { made++; Worker(drive) }

        assertSame(first, again)
        assertEquals(1, made)
    }

    @Test
    fun closingCancelsEveryWorkerMadeBefore() {
        val a = workers.of(Uuid.random()) { Worker(Uuid.random()) }!!
        val b = workers.of(Uuid.random()) { Worker(Uuid.random()) }!!

        workers.close()

        assertEquals(setOf(a, b), cancelled.toSet())
    }

    // A file event that read the credentials while the client closed asks only after the close.
    @Test
    fun noWorkerIsMadeOnceClosed() {
        workers.close()
        var made = 0

        assertNull(workers.of(Uuid.random()) { made++; Worker(Uuid.random()) })
        assertEquals(0, made)
    }
}
