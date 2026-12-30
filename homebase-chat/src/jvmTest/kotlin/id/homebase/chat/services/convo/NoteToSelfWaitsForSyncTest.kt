package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.conversationlist.awaitReadyForNoteToSelf
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unconfined: the wait has gone as far as the list lets it by the time a test looks. */
class NoteToSelfWaitsForSyncTest {

    private val me = OdinId("owner.test")
    private val noteToSelf = ChatProtocol.ConversationWithYourselfId

    private fun CoroutineScope.waitFor(list: Flow<ConversationsData>) = launch(Dispatchers.Unconfined) { list.awaitReadyForNoteToSelf() }

    private fun firstSignIn(test: suspend ConversationListHarness.() -> Unit) =
        conversationList(me, firstLoad = FirstLoad.Running(awaited = emptySet()), test = test)

    @Test
    fun aFirstSyncThatFailedOnAnEmptyListMakesNoNoteToSelfUntilASyncCompletes() = firstSignIn {
        stopped(BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.initialSyncFailed }

        val wait = scope.waitFor(stream.conversations)

        assertTrue(wait.isActive, "nothing says the server has none")
        assertNull(service.getConversation(noteToSelf))
        val tryAgain = stream.conversations.value
        assertTrue(tryAgain.initialSyncFailed && tryAgain.items.isEmpty(), "Try again stays")

        stopped(BackendEvent.DriveResult.Completed)
        withTimeout(5_000) { wait.join() }
        service.ensureNoteToSelfExists()

        assertNotNull(service.getConversation(noteToSelf), "the sync brought none, so it is made")
    }

    @Test
    fun afterTryAgainItRunsWhenThatSyncCompletes() = runTest {
        val gate = InitialLoadGate()
        val list = MutableStateFlow(ConversationsData(dataReady = false))
        val wait = backgroundScope.waitFor(list)

        list.value = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertTrue(list.value.initialSyncFailed)
        assertTrue(wait.isActive, "the first sync failed")

        list.update(gate::retry)
        assertTrue(wait.isActive, "Try again, its sync still running")
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertTrue(wait.isActive, "failed again")

        list.update(gate::retry)
        gate.syncRoundFinished(completed = true)
        list.update(gate::settle)
        assertTrue(wait.isCompleted)
    }

    @Test
    fun aListWithRowsRunsItWithoutWaitingForASync() = firstSignIn {
        fixture.seedGroup(others = listOf("alice.test", "bob.test"))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.dataReady && it.items.isNotEmpty() }

        assertTrue(scope.waitFor(stream.conversations).isCompleted)
    }

    @Test
    fun anIdentityWithNothingInItRunsItOnceItsSyncHasTheList() = firstSignIn {
        val wait = scope.waitFor(stream.conversations)
        assertTrue(wait.isActive, "the list still loads")

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        withTimeout(5_000) { wait.join() }

        assertTrue(stream.conversations.value.items.isEmpty())
    }
}
