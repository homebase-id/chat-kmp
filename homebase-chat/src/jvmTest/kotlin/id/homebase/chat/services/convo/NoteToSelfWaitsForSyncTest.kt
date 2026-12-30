package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.conversationlist.ConversationListViewModel
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unconfined: the step has gone as far as the list lets it by the time a test looks. */
class NoteToSelfWaitsForSyncTest {

    private val me = OdinId("owner.test")
    private val noteToSelf = ChatProtocol.ConversationWithYourselfId

    private fun firstSignIn(test: suspend ConversationListHarness.() -> Unit) =
        conversationList(me, firstLoad = FirstLoad.Running(awaited = emptySet()), test = test)

    private fun ConversationListHarness.noteToSelfStep(ensure: suspend () -> Unit = service::ensureNoteToSelfExists) =
        scope.launch(Dispatchers.Unconfined) {
            ConversationListViewModel.ensureNoteToSelfOnceReady(stream.conversations, fixture.credentialsManager.credentialsFlow, ensure)
        }

    @Test
    fun aFirstSyncThatFailedOnAnEmptyListMakesNoNoteToSelfUntilASyncCompletes() = firstSignIn {
        stopped(BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.initialSyncFailed }

        // The database alone can't tell: a step that went on too early is still writing when it is read.
        var reached = false
        val step = noteToSelfStep {
            reached = true
            service.ensureNoteToSelfExists()
        }

        assertNull(service.getConversation(noteToSelf), "nothing says the server has none")
        assertFalse(reached, "nor is one on its way")
        val tryAgain = stream.conversations.value
        assertTrue(tryAgain.initialSyncFailed && tryAgain.items.isEmpty(), "Try again stays")

        stopped(BackendEvent.DriveResult.Completed)
        withTimeout(5_000) { step.join() }

        assertNotNull(service.getConversation(noteToSelf), "the sync brought none, so it is made")
    }

    @Test
    fun afterTryAgainItRunsWhenThatSyncCompletes() = runTest {
        val gate = InitialLoadGate()
        val list = MutableStateFlow(ConversationsData(dataReady = false))
        val credentials = ApiCredentials.create(me, clientAccessToken = "test-token", sharedSecret = SecureByteArray(ByteArray(16)))
        var runs = 0
        backgroundScope.launch(Dispatchers.Unconfined) {
            ConversationListViewModel.ensureNoteToSelfOnceReady(list, flowOf(credentials)) { runs++ }
        }

        list.value = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertTrue(list.value.initialSyncFailed)
        assertEquals(0, runs, "the first sync failed")

        list.update(gate::retry)
        assertEquals(0, runs, "Try again, its sync still running")
        gate.syncRoundFinished(completed = false)
        list.update(gate::settle)
        assertEquals(0, runs, "failed again")

        list.update(gate::retry)
        gate.syncRoundFinished(completed = true)
        list.update(gate::settle)
        assertEquals(1, runs)
    }

    @Test
    fun aListWithRowsGetsItWithoutWaitingForASync() = firstSignIn {
        fixture.seedGroup(others = listOf("alice.test", "bob.test"))
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.dataReady && it.items.isNotEmpty() }

        withTimeout(5_000) { noteToSelfStep().join() }

        assertNotNull(service.getConversation(noteToSelf))
    }

    @Test
    fun anIdentityWithNothingInItGetsItOnceItsSyncHasTheList() = firstSignIn {
        val step = noteToSelfStep()
        assertTrue(step.isActive, "the list still loads")
        assertNull(service.getConversation(noteToSelf))

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        withTimeout(5_000) { step.join() }

        assertNotNull(service.getConversation(noteToSelf))
    }
}
