package id.homebase.chat.conversationlist

import id.homebase.chat.data.conversation
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.data.ConversationState
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class WelcomesNewUserTest {
    private fun row(id: Uuid = Uuid.random(), state: ConversationState = ConversationState.Active) =
        EnrichedConversationUiModel(conversation(id = id).copy(conversationState = state), emptyList(), emptyList())

    private val noteToSelf = row(ChatProtocol.ConversationWithYourselfId)

    private fun state(vararg rows: EnrichedConversationUiModel) = ConversationListUiState(
        activeConversations = rows.toList().toPersistentList(),
        conversationsContent = ConversationListContentState.Empty,
        hasSyncedRows = true,
    )

    @Test
    fun withNobodyToChatWith_welcomes() {
        assertTrue(state().welcomesNewUser)
        assertTrue(state(noteToSelf).welcomesNewUser)
        assertTrue(state(noteToSelf, row(state = ConversationState.Deleted)).welcomesNewUser)
    }

    @Test
    fun withAnyOtherConversation_doesNot() {
        assertFalse(state(noteToSelf, row()).welcomesNewUser)
        assertFalse(state(noteToSelf, row(state = ConversationState.Archived)).welcomesNewUser)
        assertFalse(state(noteToSelf, row(state = ConversationState.Invalid)).welcomesNewUser, "one that couldn't be read")
    }

    @Test
    fun beforeASyncHasSaidWhatTheServerHas_doesNot() {
        assertFalse(state(noteToSelf).copy(hasSyncedRows = false).welcomesNewUser)
        assertFalse(state().copy(initialSyncFailed = true).welcomesNewUser)
        assertFalse(state().copy(conversationsContent = ConversationListContentState.Loading).welcomesNewUser)
    }
}
