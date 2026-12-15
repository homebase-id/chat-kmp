package id.homebase.chat.conversationlist

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_marked
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
class MomentSendConfirmationsTest {
    private val chatDrive = Uuid.random()
    private val events = MutableSharedFlow<BackendEvent>()
    private val shown = mutableListOf<StringResource>()

    private fun kotlinx.coroutines.test.TestScope.confirmations() =
        MomentSendConfirmations(backgroundScope, events, chatDrive) { shown += it }
            .also { testScheduler.advanceUntilIdle() }

    private suspend fun completed(id: Uuid, drive: Uuid = chatDrive) = events.emit(BackendEvent.OutboxEvent.ItemCompleted(drive, id))
    private suspend fun dropped(id: Uuid) = events.emit(BackendEvent.OutboxEvent.OutboxItemDropped(chatDrive, id, attempts = 1))

    @Test
    fun saysItOnlyOnceEverySendOfTheActionIsOnTheServer() = runTest(UnconfinedTestDispatcher()) {
        val action = confirmations().action(MR.string.chat_moment_marked)
        val (share, mark) = Uuid.random() to Uuid.random()
        action.expect(share)
        action.expect(mark)
        action.arm()
        completed(share)
        assertEquals(emptyList(), shown)
        completed(mark)
        assertEquals(listOf(MR.string.chat_moment_marked), shown)
        completed(mark)
        assertEquals(1, shown.size)
    }

    @Test
    fun aSendDoneBeforeTheActionEndedIsSaidWhenItEnds() = runTest(UnconfinedTestDispatcher()) {
        val action = confirmations().action(MR.string.chat_moment_marked)
        val id = Uuid.random()
        action.expect(id)
        completed(id)
        assertEquals(emptyList(), shown)
        action.arm()
        assertEquals(listOf(MR.string.chat_moment_marked), shown)
    }

    @Test
    fun aDroppedSendSaysNothing() = runTest(UnconfinedTestDispatcher()) {
        val action = confirmations().action(MR.string.chat_moment_marked)
        val (first, second) = Uuid.random() to Uuid.random()
        action.expect(first)
        action.expect(second)
        action.arm()
        dropped(first)
        completed(second)
        assertEquals(emptyList(), shown)
    }

    @Test
    fun aCancelledActionSaysNothing() = runTest(UnconfinedTestDispatcher()) {
        val action = confirmations().action(MR.string.chat_moment_marked)
        val id = Uuid.random()
        action.expect(id)
        action.cancel()
        completed(id)
        action.arm()
        assertEquals(emptyList(), shown)
    }

    @Test
    fun anotherDrivesCompletionIsNotThisSend() = runTest(UnconfinedTestDispatcher()) {
        val action = confirmations().action(MR.string.chat_moment_marked)
        val id = Uuid.random()
        action.expect(id)
        action.arm()
        completed(id, drive = Uuid.random())
        assertEquals(emptyList(), shown)
    }
}
