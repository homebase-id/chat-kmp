package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.conversationlist.ConversationListViewModel
import id.homebase.chat.services.ChatProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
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

    @Test
    fun aFirstSyncThatFailedOnAnEmptyListMakesNoNoteToSelfUntilASyncCompletes() = firstSignIn {
        stopped(failed)
        firstLoad.value = FirstLoad.Ready(listWritten = false)
        awaitList { it.initialSyncFailed }

        val step = Step(this)

        assertNoneMade(step, "nothing says the server has none")
        val tryAgain = stream.conversations.value
        assertTrue(tryAgain.initialSyncFailed && tryAgain.items.isEmpty(), "Try again stays")

        stopped(completed)
        assertMade(step)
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
        everythingBeforeIsTakenIn(chat, from = alice)

        assertNoneMade(step, "it never got to the end")
    }

    @Test
    fun anIdentityWithNothingInItGetsItOnceItsSyncHasTheList() = firstSignIn {
        val step = Step(this)
        assertNoneMade(step, "the list still loads")

        firstLoad.value = FirstLoad.Ready(listWritten = true)

        assertMade(step)
    }
}
