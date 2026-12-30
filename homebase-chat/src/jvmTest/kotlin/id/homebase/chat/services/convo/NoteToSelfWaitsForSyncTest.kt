package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.conversationlist.awaitReadyForNoteToSelf
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * When the list's view model makes the Note to Self: its launch without the wait for credentials, which these have
 * from the start. Unconfined, so the step has run as far as the list lets it by the time a test looks.
 */
class NoteToSelfWaitsForSyncTest {

    private val me = OdinId("owner.test")
    private val noteToSelf = ChatProtocol.ConversationWithYourselfId

    private class Step(scope: CoroutineScope, list: Flow<ConversationsData>, ensure: suspend () -> Unit = {}) {
        val runs = AtomicInteger()
        val job = scope.launch(Dispatchers.Unconfined) {
            list.awaitReadyForNoteToSelf()
            runs.incrementAndGet()
            ensure()
        }
    }

    private suspend fun ConversationListHarness.awaitList(shows: (ConversationsData) -> Boolean) =
        withTimeout(5_000) { stream.conversations.first(shows) }

    private suspend fun ConversationListHarness.syncStopped(result: BackendEvent.DriveResult) =
        fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, 0, result))

    private fun firstSignIn(test: suspend ConversationListHarness.() -> Unit) =
        conversationList(me, firstLoad = FirstLoad.Running(awaited = emptySet()), test = test)

    @Test
    fun aFirstSyncThatFailedOnAnEmptyListMakesNoNoteToSelfUntilASyncCompletes() = firstSignIn {
        syncStopped(BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.initialSyncFailed }

        val step = Step(scope, stream.conversations) { service.ensureNoteToSelfExists() }

        assertEquals(0, step.runs.get(), "nothing says the server has none")
        assertNull(service.getConversation(noteToSelf))
        val tryAgain = stream.conversations.value
        assertTrue(tryAgain.initialSyncFailed && tryAgain.items.isEmpty(), "Try again stays")

        syncStopped(BackendEvent.DriveResult.Completed)
        withTimeout(5_000) { step.job.join() }

        assertEquals(1, step.runs.get())
        assertNotNull(service.getConversation(noteToSelf), "the sync brought none, so it is made")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun afterTryAgainItRunsOnceWhenThatSyncCompletes() = runTest(UnconfinedTestDispatcher()) {
        val gate = InitialLoadGate()
        val list = MutableStateFlow(ConversationsData(dataReady = false))
        val step = Step(backgroundScope, list)

        list.value = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertTrue(list.value.initialSyncFailed)
        assertEquals(0, step.runs.get(), "the first sync failed")

        list.update(gate::retry)
        assertEquals(0, step.runs.get(), "Try again, its sync still running")
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertEquals(0, step.runs.get(), "failed again")

        list.update(gate::retry)
        gate.syncRoundFinished(completed = true)
        list.update(gate::settle)
        assertEquals(1, step.runs.get())

        list.update(gate::retry)
        list.update(gate::settle)
        assertEquals(1, step.runs.get(), "once in a session")
    }

    @Test
    fun aListWithRowsRunsItWithoutWaitingForASync() = firstSignIn {
        fixture.seedGroup(others = listOf("alice.test", "bob.test"))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.dataReady && it.items.isNotEmpty() }

        assertEquals(1, Step(scope, stream.conversations).runs.get())
    }

    @Test
    fun anIdentityWithNothingInItRunsItOnceItsSyncHasTheList() = firstSignIn {
        val step = Step(scope, stream.conversations)
        assertEquals(0, step.runs.get(), "the list still loads")

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        withTimeout(5_000) { step.job.join() }

        assertEquals(1, step.runs.get())
        assertTrue(stream.conversations.value.items.isEmpty())
    }
}
