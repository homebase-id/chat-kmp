@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.conversationlist

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class JumpTargetWaiterTest {

    private val convo = Uuid.random()
    private val msg = Uuid.random()
    private val syncRequests = mutableListOf<Uuid>()
    private var local = false

    private fun waiter(arrivals: Flow<Unit>) = JumpTargetWaiter(arrivals, isMessageLocal = { local }, requestSync = { syncRequests += it })

    @Test
    fun enteringTheWait_requestsATargetedSync() = runTest {
        val job = async { waiter(MutableSharedFlow()).awaitArrival(convo, msg) }
        runCurrent()

        assertTrue(job.isActive)
        assertEquals(listOf(msg), syncRequests)

        job.cancel()
    }

    @Test
    fun messageArrivesOnADataEvent_resolvesWait() = runTest {
        val arrivals = MutableSharedFlow<Unit>()
        val job = async { waiter(arrivals).awaitArrival(convo, msg) }
        runCurrent()

        local = true
        arrivals.emit(Unit)

        assertTrue(job.await())
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun messageLandsWithNoArrivalSignal_isStillPickedUpByTheBackstopPoll() = runTest {
        // `arrivals` never emits at all — the harshest form of the subscription race.
        val job = async { waiter(MutableSharedFlow()).awaitArrival(convo, msg) }
        runCurrent()

        local = true
        advanceTimeBy(JumpTargetWaiter.POLL_INTERVAL + 100.milliseconds)

        assertTrue(job.isCompleted)
        assertTrue(job.await())
    }

    @Test
    fun syncRoundCompletingWithoutTheMessage_doesNotEndTheWait() = runTest {
        // The race itself: syncAll() overtakes the processInbox poke, so a round reports
        // Completed with 0 records while the row is still in flight.
        val arrivals = MutableSharedFlow<Unit>()
        val job = async { waiter(arrivals).awaitArrival(convo, msg) }
        runCurrent()

        repeat(3) { arrivals.emit(Unit) }
        runCurrent()

        assertTrue(job.isActive, "a 0-record sync round must not end the wait")

        // ... and the late WS push still resolves it.
        local = true
        arrivals.emit(Unit)
        assertTrue(job.await())
    }

    @Test
    fun noArrivalWithinTimeout_endsTheWait() = runTest {
        val job = async { waiter(MutableSharedFlow()).awaitArrival(convo, msg) }
        runCurrent()

        advanceTimeBy(14.seconds)
        runCurrent()
        assertTrue(job.isActive, "must not give up before the timeout")

        advanceTimeBy(2.seconds)

        assertFalse(job.await())
    }

    @Test
    fun onlyNotificationTapsWaitAtOnce_everyOtherJumpAsksTheServerFirst() = runTest {
        assertTrue(shouldWaitForJumpTarget(ConversationLoadTrigger.NotificationResolved))
        assertTrue(!shouldWaitForJumpTarget(ConversationLoadTrigger.Navigation))
        assertTrue(!shouldWaitForJumpTarget(ConversationLoadTrigger.ShareIntent))
        assertTrue(!shouldWaitForJumpTarget(ConversationLoadTrigger.Unknown))
    }

    @Test
    fun timeoutDefaultsToTheDocumentedBudget() = runTest {
        assertEquals(15.seconds, JumpTargetWaiter.DEFAULT_TIMEOUT)
    }
}
