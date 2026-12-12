package id.homebase.api.client.websockets

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionLoopTest {
    private val attempts = mutableListOf<Long>()
    private val errors = mutableListOf<Exception>()
    private var ends = 0

    // Each attempt's outcome in turn: true was answered and ended, false wasn't, null stays connected.
    private fun TestScope.loop(vararg outcomes: Boolean?) = ConnectionLoop(
        backgroundScope, "WS[test]",
        connect = {
            attempts += testScheduler.currentTime
            when (outcomes.getOrElse(attempts.size - 1) { null }) {
                true -> true
                false -> false
                null -> awaitCancellation()
            }
        },
        onAttempt = {},
        onEnd = { ends++ },
        onError = { errors += it },
        maxDelayMs = { 5_000L },
        withJitter = { it },
    )

    @Test
    fun aConnectionThatEndsIsFollowedByOneMoreAfterTheFirstBackoff() = runTest {
        loop(true).start()
        runCurrent()
        advanceTimeBy(999)
        assertEquals(listOf(0L), attempts)

        advanceTimeBy(2)
        assertEquals(listOf(0L, 1_000L), attempts)
    }

    // The ping finding a connection dead ends it; only the loop connects again, once.
    @Test
    fun aHungUpConnectionIsFollowedByExactlyOneMore() = runTest {
        val loop = loop(null, null)
        loop.start()
        runCurrent()

        loop.hangUp(answered = true)
        advanceTimeBy(60_000)

        assertEquals(listOf(0L, 1_000L), attempts)
        assertEquals(1, ends)
    }

    @Test
    fun aStoppedLoopNeverConnectsAgain() = runTest {
        val loop = loop(true, true, true)
        loop.start()
        runCurrent()

        loop.stop()
        loop.start()
        advanceTimeBy(60_000)

        assertEquals(listOf(0L), attempts)
    }

    @Test
    fun failedAttemptsBackOffToTheCapAndAReachedServerStartsOver() = runTest {
        loop(false, false, false, false, true, false).start()
        advanceTimeBy(30_000)

        // 1 s, 2 s, 4 s, then the 5 s cap; the reached server resets the next wait to 1 s.
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 12_000L, 13_000L), attempts.take(6))
    }

    @Test
    fun wakeConnectsAtOnce() = runTest {
        val loop = loop(false, false, false, null)
        loop.start()
        advanceTimeBy(3_500)
        assertEquals(listOf(0L, 1_000L, 3_000L), attempts)

        loop.wake()
        runCurrent()

        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L), attempts)
    }

    // The handshake watchdog hangs up a connection the server never answered: no fresh start for the backoff.
    @Test
    fun aHangUpBeforeTheServerAnsweredKeepsBackingOff() = runTest {
        val loop = loop(false, null, null)
        loop.start()
        advanceTimeBy(1_500)
        assertEquals(listOf(0L, 1_000L), attempts)

        loop.hangUp(answered = false)
        advanceTimeBy(1_999)
        assertEquals(listOf(0L, 1_000L), attempts)

        advanceTimeBy(2)
        assertEquals(listOf(0L, 1_000L, 3_500L), attempts)
    }

    // The foreground wakes the loop and that attempt fails too: the next wait starts over at the first.
    @Test
    fun afterAWakeTheBackoffStartsOver() = runTest {
        val loop = loop(false, false, false, false, null)
        loop.start()
        advanceTimeBy(3_500)
        loop.wake()
        runCurrent()
        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L), attempts)

        advanceTimeBy(1_001)

        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L, 4_500L), attempts)
    }

    @Test
    fun anAttemptThatThrowsIsReportedAndTheLoopGoesOn() = runTest {
        var first = true
        ConnectionLoop(
            backgroundScope, "WS[test]",
            connect = {
                attempts += testScheduler.currentTime
                if (first) {
                    first = false
                    throw IllegalStateException("no route")
                }
                awaitCancellation()
            },
            onAttempt = {}, onEnd = {}, onError = { errors += it }, maxDelayMs = { 5_000L }, withJitter = { it },
        ).start()
        advanceTimeBy(2_000)

        // By message: coroutines may hand on a copy with the stack recovered.
        assertEquals(listOf("no route"), errors.map { it.message })
        assertEquals(listOf(0L, 1_000L), attempts)
    }
}
