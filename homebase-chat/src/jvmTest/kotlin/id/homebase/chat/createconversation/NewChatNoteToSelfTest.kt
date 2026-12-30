package id.homebase.chat.createconversation

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.convo.conversationList
import id.homebase.chat.services.testOwnerSessionRepository
import id.homebase.chat.unwired
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The real new-chat view model on the real list, with a real database. */
class NewChatNoteToSelfTest {

    private val me = OdinId("owner.test")
    private val noteToSelf = ChatProtocol.ConversationWithYourselfId

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun noteToSelfIsListedOnceTheDeviceHasIt() = conversationList(me) {
        stream.runInitialLoad(atStart = true)
        stopped(BackendEvent.DriveResult.Completed)
        awaitList { it.dataReady }
        val viewModel = CreateConversationViewModel(contacts, service, unwired(), unwired(), testOwnerSessionRepository(session = null), stream)
        try {
            val without = withTimeout(5_000) { viewModel.uiState.first { it.displayItems.isNotEmpty() } }
            assertTrue(without.displayItems.none { it is CreateConversationListItem.NoteToSelf }, "its tap would open nothing")

            fixture.seedOneOnOne(other = me.domainName, conversationId = noteToSelf)
            arrives(checkNotNull(fixture.getConversationFile(noteToSelf)))

            withTimeout(5_000) { viewModel.uiState.first { state -> state.displayItems.any { it is CreateConversationListItem.NoteToSelf } } }
            assertFalse(stream.conversations.value.copy(dataReady = false).opensNoteToSelf(), "the chat list takes no row from a list that isn't ready")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }
}
