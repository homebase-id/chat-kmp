package id.homebase.chat.services

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.chat.conversationlist.withExit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class ChatMessageStreamExitTest {

    /** Nothing new has to come for them to show. */
    @Test
    fun whatIsHiddenShowsWhenTheExitIsGone() = runTest {
        val exitedAt = MutableStateFlow<Instant?>(Instant.fromEpochMilliseconds(1_000))
        val seen = mutableListOf<Pair<String, Instant?>>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { MutableStateFlow("window").withExit(exitedAt).toList(seen) }

        exitedAt.value = null

        assertEquals(listOf("window" to Instant.fromEpochMilliseconds(1_000), "window" to null), seen)
        collecting.cancel()
    }

    /** The message that adds someone back comes before the chat knows they're in it again. */
    @Test
    fun aMessageThatCameWhileOutIsThereOnceBack() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        val conversationId = ChatMessageStreamTestFixture.conversationId
        fixture.seedMessage(userDateMs = 1_000L)
        fixture.stream.loadConversation(conversationId)

        val added = fixture.buildMessageFile(userDateMs = 2_000L)
        fixture.commit(added)
        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, listOf(added)))

        assertNotNull(fixture.stream.awaitMessage(conversationId, added.uniqueId()) { it != null })
        fixture.close()
    }
}
