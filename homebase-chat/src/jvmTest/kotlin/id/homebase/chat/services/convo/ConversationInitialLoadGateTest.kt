package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.api.sync.DriveState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.textMessageHere
import id.homebase.core.avatars.ConversationAvatarModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ConversationInitialLoadGateTest {

    private val row = ConversationUiModel(
        id = Uuid.parse("11111111-1111-1111-1111-111111111111"),
        name = "alice",
        newestMessage = textMessageHere("hi"),
        latestMessageTimestamp = Instant.fromEpochMilliseconds(1_000L),
        unreadCount = 0,
        avatarInitials = "",
        avatarTiny = null,
        participants = listOf(OdinId("owner.test"), OdinId("alice.test")),
        lastRead = Instant.fromEpochMilliseconds(0L),
        admins = emptySet(),
        avatarModel = ConversationAvatarModel(
            type = ConversationAvatarModel.Type.Connection,
            odinId = OdinId("alice.test"),
        ),
    )

    /** As the list does it: what a load read is in it, and then the gate hears that it is. */
    private fun InitialLoadGate.loaded(items: List<ConversationUiModel>, wasReady: Boolean, roundsRead: Int = roundsWithRows) =
        loaded(ConversationsData(dataReady = wasReady, items = items), roundsRead).also { loadDone(roundsRead) }

    private fun InitialLoadGate.retry(current: ConversationsData): ConversationsData {
        retry()
        return retrying(current)
    }

    @Test
    fun emptyDbBeforeSync_isNotReady() {
        val gate = InitialLoadGate()
        val data = gate.settle(gate.loaded(emptyList(), wasReady = false))
        assertFalse(data.dataReady)
        assertFalse(data.initialSyncFailed)
    }

    @Test
    fun syncThatBroughtRows_countsOnceTheyAreRead() {
        val gate = InitialLoadGate()
        val beforeTheRound = gate.roundsWithRows
        val before = gate.loaded(listOf(row), wasReady = false)
        gate.rowsLanded()
        gate.syncRoundFinished(completed = true)
        assertFalse(gate.settle(before).hasSyncedRows, "the round's rows are still to be read")
        assertFalse(gate.loaded(listOf(row), wasReady = true, roundsRead = beforeTheRound).hasSyncedRows, "a read from before the round")
        assertTrue(gate.loaded(listOf(row), wasReady = true).hasSyncedRows)
    }

    @Test
    fun loadThatBeganEarlierAndEndsLast_takesTheSyncedRowsBack() {
        val gate = InitialLoadGate()
        val early = gate.roundsWithRows
        gate.rowsLanded()
        gate.syncRoundFinished(completed = true)
        assertTrue(gate.loaded(listOf(row), wasReady = true).hasSyncedRows)
        assertFalse(gate.loaded(emptyList(), wasReady = true, roundsRead = early).hasSyncedRows)
    }

    @Test
    fun anotherSession_isNotVouchedForByTheLastOnesLoad() {
        val gate = InitialLoadGate()
        gate.rowsLanded()
        gate.syncRoundFinished(completed = true)
        val stillRunning = gate.roundsWithRows
        gate.reset()
        gate.syncRoundFinished(completed = true)
        assertFalse(gate.loaded(listOf(row), wasReady = false, roundsRead = stillRunning).hasSyncedRows)
        assertTrue(gate.loaded(listOf(row), wasReady = false).hasSyncedRows)
    }

    @Test
    fun syncThatBroughtNothing_waitsForAnEarlierRoundsRows() {
        for (firstCompleted in listOf(true, false)) {
            val gate = InitialLoadGate()
            val before = gate.loaded(listOf(row), wasReady = false)
            gate.rowsLanded()
            gate.syncRoundFinished(completed = firstCompleted)
            gate.syncRoundFinished(completed = true)
            assertFalse(gate.settle(before).hasSyncedRows)
            assertTrue(gate.loaded(listOf(row), wasReady = true).hasSyncedRows)
        }
    }

    @Test
    fun syncThatBroughtNothing_countsAtOnce_andAFailedOneNever() {
        val gate = InitialLoadGate()
        val loaded = gate.loaded(listOf(row), wasReady = false)
        gate.syncRoundFinished(completed = false)
        assertFalse(gate.settle(loaded).hasSyncedRows)
        gate.syncRoundFinished(completed = true)
        assertTrue(gate.settle(loaded).hasSyncedRows)
    }

    @Test
    fun emptyDb_syncCompletesWithZeroConversations_isReadyAndEmpty() {
        val gate = InitialLoadGate()
        val loaded = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = true)
        val data = gate.settle(loaded)
        assertTrue(data.dataReady)
        assertFalse(data.initialSyncFailed)
        assertTrue(data.items.isEmpty())
    }

    @Test
    fun emptyDb_syncFails_isFailed_andRetryReturnsToLoadingThenRecovers() {
        val gate = InitialLoadGate()
        val loaded = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        val failed = gate.settle(loaded)
        assertTrue(failed.dataReady)
        assertTrue(failed.initialSyncFailed)

        val retrying = gate.retry(failed)
        assertFalse(retrying.dataReady)
        assertFalse(retrying.initialSyncFailed)
        assertEquals(retrying, gate.settle(retrying))

        gate.syncRoundFinished(completed = true)
        val recovered = gate.settle(retrying)
        assertTrue(recovered.dataReady)
        assertFalse(recovered.initialSyncFailed)
    }

    @Test
    fun retryThatFailsAgain_isFailedAgain() {
        val gate = InitialLoadGate()
        val loaded = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        val retrying = gate.retry(gate.settle(loaded))
        gate.syncRoundFinished(completed = false)
        assertTrue(gate.settle(retrying).initialSyncFailed)
    }

    @Test
    fun nonEmptyDb_isReadyImmediately_beforeAnySync() {
        val gate = InitialLoadGate()
        val data = gate.settle(gate.loaded(listOf(row), wasReady = false))
        assertTrue(data.dataReady)
        assertFalse(data.initialSyncFailed)
    }

    @Test
    fun failedSyncWithRows_isNotFailedState() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = false)
        val data = gate.settle(gate.loaded(listOf(row), wasReady = false))
        assertTrue(data.dataReady)
        assertFalse(data.initialSyncFailed)
    }

    @Test
    fun syncFinishingBeforeTheDbRead_stillReadyAfterLoad() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        val data = gate.loaded(emptyList(), wasReady = false)
        assertTrue(data.dataReady)
    }

    @Test
    fun syncRoundBeforeLoadCompletes_doesNotFlipReadyOnStaleData() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        val untouched = ConversationsData(dataReady = false)
        assertEquals(untouched, gate.settle(untouched))
    }

    @Test
    fun laterSuccessClearsFailedFlag() {
        val gate = InitialLoadGate()
        val loaded = gate.loaded(emptyList(), wasReady = false)
        gate.syncRoundFinished(completed = false)
        val failed = gate.settle(loaded)
        gate.syncRoundFinished(completed = true)
        assertFalse(gate.settle(failed).initialSyncFailed)
    }

    @Test
    fun onlyARoundThatCompletedSaysTheSyncCompleted() {
        val gate = InitialLoadGate()
        gate.seed(DriveState.Completed(totalCount = 0))
        gate.syncRoundFinished(completed = false)
        assertFalse(gate.syncCompleted.value, "a round that was cut off leaves its drive Completed too")

        gate.syncRoundFinished(completed = true)
        assertTrue(gate.syncCompleted.value)

        gate.retry(ConversationsData())
        gate.syncRoundFinished(completed = false)
        assertTrue(gate.syncCompleted.value, "what the server had is still here")

        gate.reset()
        assertFalse(gate.syncCompleted.value)
    }

    @Test
    fun afterTryAgainOnlyARoundThatCompletesSaysTheSyncCompleted() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = false)
        val retrying = gate.retry(gate.settle(gate.loaded(emptyList(), wasReady = false)))

        gate.settle(gate.loaded(listOf(row), wasReady = retrying.dataReady))
        assertFalse(gate.syncCompleted.value, "a row says nothing of the rest")
        gate.syncRoundFinished(completed = false)
        assertFalse(gate.syncCompleted.value)

        gate.syncRoundFinished(completed = true)
        assertTrue(gate.syncCompleted.value)
    }

    @Test
    fun reset_returnsToPending() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        gate.loaded(emptyList(), wasReady = false)
        gate.reset()
        assertFalse(gate.settle(gate.loaded(emptyList(), wasReady = false)).dataReady)
    }

    @Test
    fun startLaunchThrowing_endsInFailedState_notStuckLoading() = runTest {
        val gate = InitialLoadGate()
        var data = ConversationsData(dataReady = false)
        runGuardedInitialLoad(onFailure = {
            gate.loadFailed()
            data = gate.settle(data)
        }) { error("credentials not set") }
        assertTrue(data.dataReady)
        assertTrue(data.initialSyncFailed)
    }

    @Test
    fun cancellationIsNotSwallowed() = runTest {
        var failed = false
        assertFailsWith<CancellationException> {
            runGuardedInitialLoad(onFailure = { failed = true }) { throw CancellationException("cancelled") }
        }
        assertFalse(failed)
    }

    @Test
    fun syncCompletedBeforeSubscribe_seededDone_isReadyAndEmpty() {
        val gate = InitialLoadGate()
        gate.seed(DriveState.Completed(totalCount = 0))
        val data = gate.settle(gate.loaded(emptyList(), wasReady = false))
        assertTrue(data.dataReady)
        assertFalse(data.initialSyncFailed)
    }

    @Test
    fun syncFailedBeforeSubscribe_seededFailed_isFailed() {
        val gate = InitialLoadGate()
        gate.seed(DriveState.Failed("offline"))
        val data = gate.settle(gate.loaded(emptyList(), wasReady = false))
        assertTrue(data.initialSyncFailed)
    }

    @Test
    fun seedFromInFlightOrMissingDrive_staysPending() {
        val gate = InitialLoadGate()
        gate.seed(DriveState.Synchronizing())
        gate.seed(DriveState.Initialized)
        gate.seed(null)
        assertFalse(gate.settle(gate.loaded(emptyList(), wasReady = false)).dataReady)
    }

    @Test
    fun seedDoesNotOverrideAnObservedRound() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        gate.seed(DriveState.Failed("stale"))
        assertFalse(gate.settle(gate.loaded(emptyList(), wasReady = false)).initialSyncFailed)
    }

    @Test
    fun heldNothingShowsThatDidNotAlready() {
        var held = true
        val gate = InitialLoadGate { held }
        assertFalse(gate.loaded(listOf(row), wasReady = false).dataReady, "rows that are here")
        gate.syncRoundFinished(completed = false)
        val failed = gate.loaded(emptyList(), wasReady = false)
        assertFalse(failed.dataReady, "nor a sync that ended")
        assertFalse(failed.initialSyncFailed)
        assertEquals(failed, gate.settle(failed), "nor when it settles")
        assertTrue(gate.loaded(listOf(row), wasReady = true).dataReady, "what showed before stays")

        held = false
        assertTrue(gate.settle(failed).initialSyncFailed, "the sync that failed meanwhile shows once nothing holds it")
    }

    @Test
    fun onceItsSyncSaidTheListIsHereItStaysSoHoweverTheSyncGoesOn() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        val data = gate.loaded(emptyList(), wasReady = false)
        assertTrue(data.dataReady)
        assertFalse(data.initialSyncFailed)

        gate.syncRoundFinished(completed = false)
        assertFalse(gate.settle(data).initialSyncFailed, "the messages failing is not the list failing")
    }

    @Test
    fun aListThatIsHereAfterItsSyncFailedIsNoFailure() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = false)
        gate.syncRoundFinished(completed = true)
        assertFalse(gate.loaded(emptyList(), wasReady = false).initialSyncFailed)
    }

    @Test
    fun itIsNotReadyWhileTheRowsAreStillOnTheirWayIntoTheList() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = true)
        val shown = ConversationsData(dataReady = false)
        gate.loaded(shown.copy(items = listOf(row)), gate.roundsWithRows)
        assertFalse(gate.settle(shown).dataReady, "no chats, though there are")
    }

    @Test
    fun aSyncThatCompletesWhileTryAgainIsTakenInCounts() {
        val gate = InitialLoadGate()
        gate.syncRoundFinished(completed = false)
        val failed = gate.settle(gate.loaded(emptyList(), wasReady = false))
        gate.retry()
        gate.retrying(failed)
        gate.syncRoundFinished(completed = true)
        // The step was overtaken and runs again.
        val retrying = gate.retrying(failed)
        assertFalse(retrying.dataReady)
        assertTrue(gate.loaded(emptyList(), wasReady = retrying.dataReady).dataReady)
    }
}
