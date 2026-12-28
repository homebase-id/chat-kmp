package id.homebase.chat.widget

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.chat.conversationlist.ConversationListContentModel
import id.homebase.chat.conversationlist.ConversationListContentState
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.resources.MR
import id.homebase.resources.chat_search_result_conversations
import id.homebase.resources.chat_search_result_pinned
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ConversationListSearchCloseTest {
    private val pinned = conversationRow("Pinned chat", pinned = true)
    private val others = (1..40).map { conversationRow("Chat $it") }
    private val match = others[29]

    private val list = ConversationListContentState.Items(
        (listOf(
            ConversationListContentModel.Header(MR.string.chat_search_result_pinned),
            ConversationListContentModel.Conversation(pinned),
            ConversationListContentModel.Header(MR.string.chat_search_result_conversations),
        ) + others.map { ConversationListContentModel.Conversation(it) }).toPersistentList()
    )

    private fun hits(rows: List<EnrichedConversationUiModel>) = ConversationListContentState.Items(
        (listOf(ConversationListContentModel.Header(MR.string.chat_search_result_conversations)) +
            rows.map { ConversationListContentModel.Conversation(it) }).toPersistentList()
    )

    @Test
    fun a_new_search_opens_at_its_first_result() = runComposeUiTest {
        var state by mutableStateOf(ConversationListUiState(conversationsContent = list))
        val search = TextFieldState()
        setConversationListPane(search) { state }

        runOnIdle {
            search.setTextAndPlaceCursorAtEnd("Chat")
            state = state.copy(searchContent = hits(others))
        }
        waitForIdle()
        onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        waitForIdle()

        runOnIdle {
            search.clearText()
            state = state.copy(searchContent = null)
        }
        waitForIdle()
        runOnIdle {
            search.setTextAndPlaceCursorAtEnd("Other")
            state = state.copy(searchContent = hits((1..40).map { conversationRow("Other $it") }))
        }
        waitForIdle()
        onNodeWithText("Other 1").assertIsDisplayed()
    }

    @Test
    fun closing_search_shows_the_full_list_at_the_top_at_once() = runComposeUiTest {
        searchThenClose(scrollToIndex = null)
        onNodeWithText("Pinned chat").assertIsDisplayed()
    }

    @Test
    fun closing_search_keeps_the_list_where_it_was_scrolled() = runComposeUiTest {
        searchThenClose(scrollToIndex = 22)
        onNodeWithText("Chat 20").assertIsDisplayed()
        onNodeWithText("Pinned chat").assertDoesNotExist()
    }

    private fun ComposeUiTest.searchThenClose(scrollToIndex: Int?) {
        var state by mutableStateOf(ConversationListUiState(conversationsContent = list))
        val search = TextFieldState()
        setConversationListPane(search) { state }
        if (scrollToIndex != null) {
            onNode(hasScrollToIndexAction()).performScrollToIndex(scrollToIndex)
            waitForIdle()
        }

        runOnIdle {
            search.setTextAndPlaceCursorAtEnd("30")
            state = state.copy(searchContent = hits(listOf(match)))
        }
        waitForIdle()
        onNodeWithText(match.conversation.name).assertIsDisplayed()
        onNodeWithText("Pinned chat").assertDoesNotExist()

        // The view model clears searchContent only after its debounce; the list must not wait for it.
        runOnIdle { search.clearText() }
        waitForIdle()
    }
}
