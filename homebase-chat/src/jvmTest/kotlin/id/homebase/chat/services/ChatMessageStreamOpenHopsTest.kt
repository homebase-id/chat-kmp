@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi

/**
 * The chat screen opens a conversation from the main thread, which is busy composing the
 * pane transition. Every resume on it waits for a free frame, so the load must come back at most once.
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

    private suspend fun callerResumes(load: suspend () -> Unit): Int {
        val caller = CountingDispatcher()
        try {
            withContext(caller) {
                caller.dispatches.set(0)
                load()
            }
            return caller.dispatches.get()
        } finally {
            caller.thread.shutdown()
        }
    }

    // None when the load finishes before the caller has suspended.
    private suspend fun assertResumesAtMostOnce(load: suspend () -> Unit) {
        val resumes = callerResumes(load)
        assertTrue(resumes <= 1, "resumed the caller $resumes times")
    }

    @Test
    fun loadConversation_resumesTheCallerAtMostOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        repeat(5) { fixture.seedMessage(userDateMs = 1_000L + it) }

        assertResumesAtMostOnce { fixture.stream.loadConversation(conversationId) }
        fixture.close()
    }

    @Test
    fun loadConversationAroundMessage_resumesTheCallerAtMostOnce() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        val ids = (0 until 5).map { fixture.seedMessage(userDateMs = 1_000L + it) }

        assertResumesAtMostOnce { fixture.stream.loadConversationAroundMessage(conversationId, ids[2]) }
        fixture.close()
    }
}
