@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi

/**
 * The chat screen opens a conversation from the main thread, which is busy composing the
 * pane transition. Every resume on it waits for a free frame, so the load must come back once.
 */
class ChatMessageStreamOpenHopsTest {

    private val conversationId = ChatMessageStreamTestFixture.conversationId

    private class CountingDispatcher : CoroutineDispatcher() {
        private val thread = Executors.newSingleThreadExecutor()
        val dispatches = AtomicInteger()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches.incrementAndGet()
            thread.execute(block)
        }

        fun close() = thread.shutdown()
    }

    @Test
    fun loadConversation_resumesTheCallerOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        repeat(5) { fixture.seedMessage(userDateMs = 1_000L + it) }
        val caller = CountingDispatcher()

        withContext(caller) {
            caller.dispatches.set(0)
            fixture.stream.loadConversation(conversationId)
        }

        assertEquals(1, caller.dispatches.get())
        caller.close()
        fixture.close()
    }

    @Test
    fun loadConversationAroundMessage_resumesTheCallerOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        val ids = (0 until 5).map { fixture.seedMessage(userDateMs = 1_000L + it) }
        val caller = CountingDispatcher()

        withContext(caller) {
            caller.dispatches.set(0)
            fixture.stream.loadConversationAroundMessage(conversationId, ids[2])
        }

        assertEquals(1, caller.dispatches.get())
        caller.close()
        fixture.close()
    }
}
