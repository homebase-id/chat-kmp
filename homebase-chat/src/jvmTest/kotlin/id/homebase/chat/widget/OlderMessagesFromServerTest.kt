@file:OptIn(ExperimentalTestApi::class)

package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.messageListKey
import id.homebase.chat.data.chatMessage
import id.homebase.chat.services.CHAT_START
import id.homebase.chat.services.LoadFailure
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.error_unreachable
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** The top of a chat's list while the server may have more, with the list's own scrolling around it. */
class OlderMessagesFromServerTest {

    private val conversationId = Uuid.random()

    private fun messages(count: Int) = List(count) { MessageListContentModel.Message(chatMessage(author = null)) }

    private inner class Chat(messages: List<MessageListContentModel>) {
        val list = LazyListState(firstVisibleItemIndex = Int.MAX_VALUE)
        lateinit var scope: CoroutineScope
        var asked = 0
        var state by mutableStateOf(
            MessageListUiState(
                isLoadingMessages = false, filledFrom = null,
                messages = (listOf(MessageListContentModel.LoadServerHistory) + messages).toPersistentList(),
            ),
        )

        val newestIsInView get() = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index == list.layoutInfo.totalItemsCount - 1

        fun scrollTo(index: Int) {
            scope.launch { list.scrollToItem(index) }
        }

        fun load() {
            asked++
            state = state.copy(isLoadingOlderFromServer = true, olderFromServerFailure = null)
        }

        fun land(older: List<MessageListContentModel>, more: Boolean = true) {
            val top = if (more) MessageListContentModel.LoadServerHistory else MessageListContentModel.Header
            state = state.copy(
                isLoadingOlderFromServer = false, filledFrom = if (more) TimeRowCursor(UnixTimeUtc(1_000L - asked)) else CHAT_START,
                messages = (listOf(top) + older + state.messages.drop(1)).toPersistentList(),
            )
        }

        fun fail(canTryAgain: Boolean = true) {
            state = state.copy(
                isLoadingOlderFromServer = false,
                olderFromServerFailure = LoadFailure(FailureReason.Known(MR.string.error_unreachable), canTryAgain),
            )
        }
    }

    private fun ComposeUiTest.show(chat: Chat) {
        setContent {
            val rows = chat.state.messages
            val bottom = rememberUpdatedState((rows.lastOrNull() as? MessageListContentModel.Message)?.message?.id to false)
            KeepPlaceWhenOlderLand(chat.list, conversationId, rows)
            chat.scope = rememberCoroutineScope()
            LazyColumn(Modifier.size(300.dp, 600.dp), state = chat.list, contentPadding = PaddingValues(vertical = 24.dp)) {
                items(rows, key = ::messageListKey) { row ->
                    // The spinner never lets the test come to rest: it has a test of its own.
                    if (row is MessageListContentModel.LoadServerHistory && !chat.state.isLoadingOlderFromServer) {
                        MoreMessagesRow(isLoading = false, failure = chat.state.olderFromServerFailure, onTryAgain = chat::load)
                    } else {
                        Box(Modifier.fillMaxWidth().height(50.dp))
                    }
                }
                listEnd()
            }
            AutoFollowNewItems(chat.list, conversationId, bottom, rememberUpdatedState(false))
            KeepListEndInView(chat.list, conversationId)
            LoadOlderFromServerNearTop(chat.list, conversationId, chat.state, chat::load)
        }
        waitForIdle()
    }

    @Test
    fun aChatThatWasEmptyShowsItsNewestAndAsksOnce() = runComposeUiTest {
        val chat = Chat(emptyList())
        show(chat)
        assertEquals(1, chat.asked)
        chat.land(messages(75))
        waitForIdle()
        assertTrue(chat.newestIsInView)
        assertEquals(1, chat.asked)
    }

    @Test
    fun aChatWithOneMessageStaysOnItAndAsksOnce() = runComposeUiTest {
        val chat = Chat(messages(1))
        show(chat)
        chat.land(messages(75))
        waitForIdle()
        assertTrue(chat.newestIsInView)
        assertEquals(1, chat.asked)
    }

    @Test
    fun aFullWindowAsksOnlyNearItsTopAndDoesntJump() = runComposeUiTest {
        val chat = Chat(messages(75))
        show(chat)
        assertEquals(0, chat.asked)
        chat.scrollTo(0)
        waitForIdle()
        assertEquals(1, chat.asked)
        fun place() = chat.list.layoutInfo.visibleItemsInfo.filter { it.index > 0 && it.key != LIST_END_KEY }.associate { it.key to it.offset }
        val before = place()

        chat.land(messages(75))
        waitForIdle()

        val after = place()
        val stayed = before.keys.first()
        assertEquals(before[stayed], assertNotNull(after[stayed], "the first message in view is gone"))
        assertEquals(1, chat.asked)
    }

    @Test
    fun aPageThatShowsNothingNewIsFollowedByTheNext() = runComposeUiTest {
        val chat = Chat(messages(3))
        show(chat)
        chat.land(emptyList())
        waitForIdle()
        assertEquals(2, chat.asked)
        chat.land(emptyList(), more = false)
        waitForIdle()
        assertEquals(2, chat.asked)
    }

    @Test
    fun aFailedLoadIsOnlyTriedAgainByTheUser() = runComposeUiTest {
        val chat = Chat(messages(20))
        show(chat)
        chat.scrollTo(0)
        waitForIdle()
        chat.fail()
        waitForIdle()
        chat.scrollTo(20)
        waitForIdle()
        chat.scrollTo(0)
        waitForIdle()
        assertEquals(1, chat.asked)

        waitUntil { onAllNodesWithText("Try again").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Failed to load older messages: Couldn't reach your Homebase", substring = true).assertExists()
        onNodeWithText("Try again").performClick()
        waitForIdle()
        assertEquals(2, chat.asked)
        onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun aFailureThatWouldHappenAgainOnlySaysWhy() = runComposeUiTest {
        val chat = Chat(emptyList())
        show(chat)
        chat.fail(canTryAgain = false)
        waitUntil { onAllNodesWithText("Failed to load older messages", substring = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Try again").assertDoesNotExist()
        assertEquals(1, chat.asked)
    }

    @Test
    fun whileItLoadsTheRowIsASpinnerAndNoButton() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent { MoreMessagesRow(isLoading = true, onTryAgain = {}) }
        mainClock.advanceTimeByFrame()
        onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        onNodeWithText("Try again").assertDoesNotExist()
    }
}
