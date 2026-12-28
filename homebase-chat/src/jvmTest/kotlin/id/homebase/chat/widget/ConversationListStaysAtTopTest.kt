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
        listThen(scrollToIndex = null) { listOf(conversationRow("Just arrived")) + chats }
        onNodeWithText("Just arrived").assertIsDisplayed()
    }

    @Test
    fun a_chat_that_moves_up_shows_when_the_list_is_at_its_top() = runComposeUiTest {
        listThen(scrollToIndex = null) { listOf(chats[30]) + (chats - chats[30]) }
        onNodeWithText("Chat 31").assertIsDisplayed()
    }

    @Test
    fun a_list_that_was_scrolled_down_stays_where_it_is() = runComposeUiTest {
        listThen(scrollToIndex = 20) { listOf(conversationRow("Just arrived")) + chats }
        onNodeWithText("Chat 21").assertIsDisplayed()
        onNodeWithText("Just arrived").assertDoesNotExist()
    }

    private fun ComposeUiTest.listThen(scrollToIndex: Int?, rows: () -> List<EnrichedConversationUiModel>) {
        var state by mutableStateOf(state(chats))
        setConversationListPane(TextFieldState()) { state }
        waitForIdle()
        if (scrollToIndex != null) onNode(hasScrollToIndexAction()).performScrollToIndex(scrollToIndex)
        waitForIdle()
        runOnIdle { state = state(rows()) }
        waitForIdle()
    }
}
