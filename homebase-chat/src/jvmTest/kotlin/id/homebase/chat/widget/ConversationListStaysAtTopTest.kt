package id.homebase.chat.widget

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.chat.conversationlist.ConversationListContentModel
import id.homebase.chat.conversationlist.ConversationListContentState
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ConversationListStaysAtTopTest {
    private val chats = (1..40).map { conversationRow("Chat $it") }

    private fun state(rows: List<EnrichedConversationUiModel>) = ConversationListUiState(
        conversationsContent = ConversationListContentState.Items(
            rows.map { ConversationListContentModel.Conversation(it) }.toPersistentList(),
        ),
    )

    @Test
    fun a_new_chat_shows_when_the_list_is_at_its_top() = runComposeUiTest {
        listThen(listOf(conversationRow("Just arrived")) + chats)
        onNodeWithText("Just arrived").assertIsDisplayed()
    }

    @Test
    fun a_chat_that_moves_up_shows_when_the_list_is_at_its_top() = runComposeUiTest {
        listThen(listOf(chats[30]) + (chats - chats[30]))
        onNodeWithText("Chat 31").assertIsDisplayed()
    }

    @Test
    fun a_list_that_was_scrolled_down_stays_where_it_is() = runComposeUiTest {
        listThen(listOf(conversationRow("Just arrived")) + chats, scrolledTo = 20)
        onNodeWithText("Chat 21").assertIsDisplayed()
        onNodeWithText("Just arrived").assertDoesNotExist()
    }

    @Test
    fun turning_on_the_unread_filter_shows_its_chip_and_then_a_new_chat() = runComposeUiTest {
        var state by mutableStateOf(state(chats))
        setConversationListPane(TextFieldState()) { state }

        runOnIdle { state = state(chats).copy(filterByUnread = true) }
        waitForIdle()
        onNodeWithText("Filtered by unread").assertIsDisplayed()

        runOnIdle { state = state(listOf(conversationRow("Just arrived")) + chats).copy(filterByUnread = true) }
        waitForIdle()
        onNodeWithText("Just arrived").assertIsDisplayed()
    }

    private fun ComposeUiTest.listThen(rows: List<EnrichedConversationUiModel>, scrolledTo: Int? = null) {
        var state by mutableStateOf(state(chats))
        setConversationListPane(TextFieldState()) { state }
        if (scrolledTo != null) onNode(hasScrollToIndexAction()).performScrollToIndex(scrolledTo)
        waitForIdle()
        runOnIdle { state = state(rows) }
        waitForIdle()
    }
}
