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

    private enum class Attempt { AnsweredEnds, Fails, Stays, AnsweredStays, AnsweredDrops }

    // Each attempt's outcome in turn; any after the last stays connected, unanswered.
    private fun TestScope.loop(vararg outcomes: Attempt): ConnectionLoop {
        lateinit var loop: ConnectionLoop
        loop = ConnectionLoop(
            backgroundScope, "WS[test]",
            connect = {
                attempts += testScheduler.currentTime
                when (outcomes.getOrElse(attempts.size - 1) { Attempt.Stays }) {
                    Attempt.AnsweredEnds -> loop.answered()
                    Attempt.Fails -> {}
                    Attempt.Stays -> awaitCancellation()
                    Attempt.AnsweredStays -> {
                        loop.answered()
                        awaitCancellation()
                    }
                    Attempt.AnsweredDrops -> {
                        loop.answered()
                        throw IllegalStateException("Software caused connection abort")
                    }
                }
            },
            onEnd = { ends++ },
            onError = { errors += it },
            maxDelayMs = { 5_000L },
            withJitter = { it },
        )
        return loop
    }

    @Test
    fun aConnectionThatEndsIsFollowedByOneMoreAfterTheFirstBackoff() = runTest {
        loop(Attempt.AnsweredEnds).start()
        runCurrent()
        advanceTimeBy(999)
        assertEquals(listOf(0L), attempts)

        advanceTimeBy(2)
        assertEquals(listOf(0L, 1_000L), attempts)
    }

    // The ping finding a connection dead ends it; only the loop connects again, once.
    @Test
    fun aHungUpConnectionIsFollowedByExactlyOneMore() = runTest {
        val loop = loop(Attempt.AnsweredStays, Attempt.Stays)
        loop.start()
        runCurrent()

        loop.hangUp()
        advanceTimeBy(60_000)

        assertEquals(listOf(0L, 1_000L), attempts)
        assertEquals(1, ends)
    }

    @Test
    fun aStoppedLoopNeverConnectsAgain() = runTest {
        val loop = loop(Attempt.AnsweredEnds, Attempt.AnsweredEnds, Attempt.AnsweredEnds)
        loop.start()
        runCurrent()

        loop.stop()
        loop.start()
        advanceTimeBy(60_000)

        assertEquals(listOf(0L), attempts)
    }

    @Test
    fun failedAttemptsBackOffToTheCapAndAReachedServerStartsOver() = runTest {
        loop(Attempt.Fails, Attempt.Fails, Attempt.Fails, Attempt.Fails, Attempt.AnsweredEnds, Attempt.Fails).start()
        advanceTimeBy(30_000)

        // 1 s, 2 s, 4 s, then the 5 s cap; the reached server resets the next wait to 1 s.
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 12_000L, 13_000L), attempts.take(6))
    }

    @Test
    fun wakeConnectsAtOnce() = runTest {
        val loop = loop(Attempt.Fails, Attempt.Fails, Attempt.Fails)
        loop.start()
        advanceTimeBy(3_500)
        assertEquals(listOf(0L, 1_000L, 3_000L), attempts)

        loop.wake()
        runCurrent()

        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L), attempts)
    }

    // The ping hangs up a connection the server answered after earlier attempts failed: the backoff starts over.
    @Test
    fun hangingUpAnAnsweredConnectionStartsTheBackoffOver() = runTest {
        val loop = loop(Attempt.Fails, Attempt.Fails, Attempt.AnsweredStays)
        loop.start()
        advanceTimeBy(3_500)
        assertEquals(listOf(0L, 1_000L, 3_000L), attempts)

        loop.hangUp()
        advanceTimeBy(1_001)

        assertEquals(listOf(0L, 1_000L, 3_000L, 4_500L), attempts)
    }

    // The handshake watchdog hangs up a connection the server never answered: no fresh start for the backoff.
    @Test
    fun aHangUpBeforeTheServerAnsweredKeepsBackingOff() = runTest {
        val loop = loop(Attempt.Fails, Attempt.Stays)
        loop.start()
        advanceTimeBy(1_500)
        assertEquals(listOf(0L, 1_000L), attempts)

        loop.hangUp()
        advanceTimeBy(1_999)
        assertEquals(listOf(0L, 1_000L), attempts)

        advanceTimeBy(2)
        assertEquals(listOf(0L, 1_000L, 3_500L), attempts)
    }

    // The foreground wakes the loop and that attempt fails too: the next wait starts over at the first.
    @Test
    fun afterAWakeTheBackoffStartsOver() = runTest {
        val loop = loop(Attempt.Fails, Attempt.Fails, Attempt.Fails, Attempt.Fails)
        loop.start()
        advanceTimeBy(3_500)
        loop.wake()
        runCurrent()
        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L), attempts)

        advanceTimeBy(1_001)

        assertEquals(listOf(0L, 1_000L, 3_000L, 3_500L, 4_500L), attempts)
    }

    // The network cutting a connection the server answered is a drop: reported, and the backoff starts over.
    @Test
    fun anAnsweredConnectionThatDropsStartsTheBackoffOver() = runTest {
        loop(Attempt.Fails, Attempt.Fails, Attempt.AnsweredDrops).start()
        advanceTimeBy(4_001)

        assertEquals(listOf(0L, 1_000L, 3_000L, 4_000L), attempts)
        assertEquals(listOf("Software caused connection abort"), errors.map { it.message })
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
