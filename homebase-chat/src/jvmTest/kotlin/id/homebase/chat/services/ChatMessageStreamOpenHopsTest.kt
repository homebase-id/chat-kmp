@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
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
        val thread = Executors.newSingleThreadExecutor()
        val dispatches = AtomicInteger()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches.incrementAndGet()
            thread.execute(block)
        }
    }

    private val caller = CountingDispatcher()

    // withContext hands a result back without dispatching when the work finishes before the
    // caller suspends, which would leave the resume uncounted; queueing behind the caller rules that out.
    private val startsAfterCallerSuspends = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            caller.thread.execute { Dispatchers.Default.dispatch(context, block) }
        }
    }

    @AfterTest
    fun shutDownCaller() {
        caller.thread.shutdown()
    }

    private suspend fun callerResumes(load: suspend () -> Unit): Int {
        withContext(caller) {
            caller.dispatches.set(0)
            load()
        }
        return caller.dispatches.get()
    }

    @Test
    fun loadConversation_resumesTheCallerOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this, dispatcher = startsAfterCallerSuspends)
        repeat(5) { fixture.seedMessage(userDateMs = 1_000L + it) }

        assertEquals(1, callerResumes { fixture.stream.loadConversation(conversationId) })
        fixture.close()
    }

    @Test
    fun loadConversationAroundMessage_resumesTheCallerOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this, dispatcher = startsAfterCallerSuspends)
        val ids = (0 until 5).map { fixture.seedMessage(userDateMs = 1_000L + it) }

        assertEquals(1, callerResumes { fixture.stream.loadConversationAroundMessage(conversationId, ids[2]) })
        fixture.close()
    }
}
