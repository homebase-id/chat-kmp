package id.homebase.chat.conversationlist

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_marked
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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

    private fun TestScope.confirmations() =
        MomentSendConfirmations(backgroundScope, events, chatDrive) { shown += it }

    private suspend fun MomentSendConfirmations.sent(vararg ids: Uuid, wentWell: Boolean = true) =
        track(MR.string.chat_moment_marked, wentWell = { wentWell }) { onSending -> ids.forEach { onSending(it) } }

    private suspend fun completed(id: Uuid, drive: Uuid = chatDrive) = events.emit(BackendEvent.OutboxEvent.ItemCompleted(drive, id))
    private suspend fun dropped(id: Uuid) = events.emit(BackendEvent.OutboxEvent.OutboxItemDropped(chatDrive, id, attempts = 1))

    @Test
    fun saysItOnceEverySendOfTheActionIsOnTheServer() = runTest(UnconfinedTestDispatcher()) {
        val (share, mark) = Uuid.random() to Uuid.random()
        confirmations().sent(share, mark)
        completed(share)
        assertEquals(emptyList(), shown)
        completed(mark)
        assertEquals(listOf(MR.string.chat_moment_marked), shown)
        completed(mark)
        assertEquals(1, shown.size)
    }

    @Test
    fun aSendDoneBeforeTheActionEndedIsSaidWhenItEnds() = runTest(UnconfinedTestDispatcher()) {
        val id = Uuid.random()
        val ended = CompletableDeferred<Unit>()
        val confirmations = confirmations()
        launch {
            confirmations.track(MR.string.chat_moment_marked, wentWell = { true }) { onSending ->
                onSending(id)
                ended.await()
            }
        }
        completed(id)
        assertEquals(emptyList(), shown)
        ended.complete(Unit)
        assertEquals(listOf(MR.string.chat_moment_marked), shown)
    }

    @Test
    fun aDroppedSendSaysNothing() = runTest(UnconfinedTestDispatcher()) {
        val (first, second) = Uuid.random() to Uuid.random()
        confirmations().sent(first, second)
        dropped(first)
        completed(second)
        assertEquals(emptyList(), shown)
    }

    @Test
    fun anActionThatDidNotGoWellSaysNothing() = runTest(UnconfinedTestDispatcher()) {
        val id = Uuid.random()
        confirmations().sent(id, wentWell = false)
        completed(id)
        assertEquals(emptyList(), shown)
    }

    @Test
    fun anotherDrivesCompletionIsNotThisSend() = runTest(UnconfinedTestDispatcher()) {
        val id = Uuid.random()
        confirmations().sent(id)
        completed(id, drive = Uuid.random())
        assertEquals(emptyList(), shown)
    }
}
