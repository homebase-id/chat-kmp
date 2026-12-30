package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.sync.DriveState
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.conversationlist.ConversationListViewModel
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
    private val alice = OdinId("alice.test")
    private val noteToSelf = ChatProtocol.ConversationWithYourselfId
    private val failed = BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network)
    private val completed = BackendEvent.DriveResult.Completed

    /** [reached]: the database alone can't tell, as a step that went on too early is still writing when it is read. */
    private class Step(list: ConversationListHarness) {
        @Volatile
        var listWhenReached: ConversationsData? = null
        val reached get() = listWhenReached != null
        val job = list.scope.launch(Dispatchers.Unconfined) {
            ConversationListViewModel.ensureNoteToSelfAfterSync(list.stream.syncCompleted, list.stream.conversations) {
                listWhenReached = list.stream.conversations.value
                list.service.ensureNoteToSelfExists()
            }
        }
    }

    private suspend fun ConversationListHarness.assertNoneMade(step: Step, why: String) {
        assertFalse(step.reached, why)
        assertNull(service.getConversation(noteToSelf), why)
    }

    private suspend fun ConversationListHarness.assertMade(step: Step) {
        withTimeout(5_000) { step.job.join() }
        assertNotNull(service.getConversation(noteToSelf))
    }

    private suspend fun ConversationListHarness.storedChat() = fixture.seedGroup(others = listOf(alice.domainName, "bob.test"))

    private fun firstSignIn(test: suspend ConversationListHarness.() -> Unit) =
        conversationList(me, firstLoad = FirstLoad.Running(awaited = emptySet()), test = test)

    private suspend fun ConversationListHarness.firstSyncFailsOnAnEmptyList() {
        stopped(failed)
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.initialSyncFailed }
    }

    @Test
    fun aFirstSyncThatFailedOnAnEmptyListMakesNoNoteToSelfUntilASyncCompletes() = firstSignIn {
        firstSyncFailsOnAnEmptyList()

        val step = Step(this)

        assertNoneMade(step, "nothing says the server has none")
        val tryAgain = stream.conversations.value
        assertTrue(tryAgain.initialSyncFailed && tryAgain.items.isEmpty(), "Try again stays")

        stopped(completed)
        assertMade(step)
    }

    @Test
    fun aRowHeardLiveAfterAFailedFirstSyncMakesNone() = firstSignIn {
        firstSyncFailsOnAnEmptyList()
        arrives(checkNotNull(fixture.getConversationFile(storedChat())))
        // Only the next round's end takes "Try again" off a list that got a row meanwhile.
        stopped(failed)
        awaitList { it.items.isNotEmpty() && !it.initialSyncFailed }

        val step = Step(this)

        assertNoneMade(step, "one chat heard live says nothing of the rest")

        stopped(completed)
        assertMade(step)
    }

    @Test
    fun aFirstSyncThatFailsAfterWritingSomeRowsMakesNone() = firstSignIn {
        storedChat()
        stopped(failed, files = 1)
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.dataReady && it.items.isNotEmpty() }

        assertNoneMade(Step(this), "the round ended before the list was whole")
    }

    @Test
    fun storedRowsGetNoneUntilARoundCompletes() = conversationList(me) {
        storedChat()
        stream.runInitialLoad(atStart = true)
        assertTrue(stream.conversations.value.dataReady)

        val step = Step(this)

        assertNoneMade(step, "the rows are from an earlier session")

        stopped(completed)
        assertMade(step)
    }

    @Test
    fun anEmptyRoundDuringAFirstLoadMakesNoneUntilTheListOpens() = firstSignIn {
        stream.runInitialLoad(atStart = true)
        val step = Step(this)

        stopped(completed)
        withTimeout(5_000) { stream.syncCompleted.first { it } }
        assertNoneMade(step, "the first load's opening is still to come")

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        assertMade(step)

        assertTrue(step.listWhenReached?.dataReady == true, "a reload still on its way would drop its row")
    }

    @Test
    fun aRoundThatWasCutOffMakesNone() = conversationList(me) {
        val chat = storedChat()
        stream.runInitialLoad(atStart = true)
        val step = Step(this)

        stopped(BackendEvent.DriveResult.Cancelled)
        // Events are taken in one after the other: once the row has this message, the stop before it is done.
        arrives(textMessage(chat, "hello", sentAt = System.currentTimeMillis() + 60_000, from = alice))
        awaitList { data -> data.items.any { it.lastMessage?.text == "hello" } }

        assertNoneMade(step, "it never got to the end")
    }

    @Test
    fun anIdentityWithNothingInItGetsItOnceItsSyncHasTheList() = firstSignIn {
        val step = Step(this)
        assertNoneMade(step, "the list still loads")

        firstLoad.value = FirstLoad.Ready(listWritten = true)

        assertMade(step)
    }

    /** Where the list can't be started: "Try again" and a drive's state at the start. */
    private class AtTheGate(scope: CoroutineScope) {
        val gate = InitialLoadGate()
        val list = MutableStateFlow(ConversationsData(dataReady = false))
        var runs = 0

        init {
            scope.launch(Dispatchers.Unconfined) { ConversationListViewModel.ensureNoteToSelfAfterSync(gate.syncCompleted, list) { runs++ } }
        }

        fun loaded(vararg rows: ConversationUiModel) {
            list.update { gate.loaded(rows.toList(), wasReady = it.dataReady) }
            list.update(gate::settle)
        }

        fun roundEnds(completed: Boolean) {
            gate.syncRoundFinished(completed)
            list.update(gate::settle)
        }

        fun tryAgain() = list.update(gate::retry)
    }

    private fun atTheGate(test: AtTheGate.() -> Unit) = runTest { AtTheGate(backgroundScope).test() }

    @Test
    fun afterTryAgainItRunsWhenThatSyncCompletes() = atTheGate {
        loaded()
        roundEnds(completed = false)
        assertTrue(list.value.initialSyncFailed)
        assertEquals(0, runs, "the first sync failed")

        tryAgain()
        assertEquals(0, runs, "Try again, its sync still running")
        roundEnds(completed = false)
        assertEquals(0, runs, "failed again")

        tryAgain()
        roundEnds(completed = true)
        assertEquals(1, runs)
    }

    @Test
    fun aRowThatComesAfterTryAgainMakesNoneBeforeThatSyncCompletes() = atTheGate {
        loaded()
        roundEnds(completed = false)

        tryAgain()
        loaded(aliceRow)
        assertTrue(list.value.dataReady)
        assertEquals(0, runs, "its sync still runs")

        roundEnds(completed = true)
        assertEquals(1, runs)
    }

    @Test
    fun storedRowsAndADriveLeftCompletedStillWaitForARound() = atTheGate {
        gate.seed(DriveState.Completed(totalCount = 0))
        loaded(aliceRow)
        assertTrue(list.value.dataReady)
        assertEquals(0, runs, "a round that was cut off leaves its drive Completed too")

        roundEnds(completed = true)
        assertEquals(1, runs)
    }
}
