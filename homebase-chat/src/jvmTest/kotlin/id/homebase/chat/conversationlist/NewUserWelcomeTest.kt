package id.homebase.chat.conversationlist

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.widget.OfflineAvatarKoin
import id.homebase.chat.widget.conversationRow
import kotlinx.collections.immutable.persistentListOf
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NewUserWelcomeTest {
    private val invited = mutableListOf<String>()
    private var added = 0

    private val noteToSelf = conversationRow("Note to Self", pinned = true)
        .let { it.copy(conversation = it.conversation.copy(id = ChatProtocol.ConversationWithYourselfId, isGroup = false)) }

    private fun newUser(identity: String = "frodo.baggins.demo.rocks") = ConversationListUiState(
        activeConversations = persistentListOf(noteToSelf),
        conversationsContent = ConversationListContentState.Items(
            persistentListOf(ConversationListContentModel.Conversation(noteToSelf)),
        ),
        ownerSession = OwnerSession(OdinId(identity), "Frodo Baggins", "Frodo", "Baggins", null, null, null, null),
        hasSyncedRows = true,
    )

    private fun ComposeUiTest.show(state: ConversationListUiState, dark: Boolean = false, searchText: String = "") {
        setContent {
            KoinIsolatedContext(OfflineAvatarKoin) {
                ChatTab(state, dark, searchText, onInviteFriend = { invited += it }, onAddContact = { added++ })
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.save(name: String) = saveShot("welcome-shots", name)

    private fun ComposeUiTest.assertWelcomeShownOnce(identity: String) {
        onAllNodesWithText("Invite a friend").assertCountEquals(1)
        onAllNodesWithText(identity).assertCountEquals(1)
        onNodeWithText("Welcome home, Frodo").assertExists()
        onNodeWithText("Select a conversation").assertDoesNotExist()
        onNodeWithText("Invite a friend").performClick()
        onNodeWithText("Add someone already on Homebase").performClick()
        assertEquals(listOf(identity), invited)
        assertEquals(1, added)
    }

    @Test
    fun phone_welcomesInTheList() = runDesktopComposeUiTest(390, 800) {
        show(newUser())
        save("phone")
        assertWelcomeShownOnce("frodo.baggins.demo.rocks")
    }

    @Test
    fun smallPhone_fitsALongIdentity() = runDesktopComposeUiTest(360, 640) {
        val identity = "bartholomew.featherstonehaugh.demo.rocks"
        show(newUser(identity), dark = true)
        save("small-phone-long-dark")
        assertWelcomeShownOnce(identity)
    }

    @Test
    fun wideWindow_welcomesBesideTheList() = runDesktopComposeUiTest(1100, 720) {
        show(newUser())
        save("desktop")
        onNodeWithText("End-to-end encrypted, on a server you own").assertExists()
        assertWelcomeShownOnce("frodo.baggins.demo.rocks")
    }

    @Test
    fun shortWideWindow_keepsThePrivacyNoteBelowTheButtons() = runDesktopComposeUiTest(900, 560) {
        show(newUser())
        save("desktop-short")
        val lastButton = onNodeWithText("Add someone already on Homebase").getUnclippedBoundsInRoot()
        val note = onNodeWithText("End-to-end encrypted, on a server you own").getUnclippedBoundsInRoot()
        assertTrue(note.top >= lastButton.bottom, "note at ${note.top}, button ends at ${lastButton.bottom}")
    }

    @Test
    fun wideWindow_dark() = runDesktopComposeUiTest(1100, 720) {
        show(newUser(), dark = true)
        save("desktop-dark")
        assertWelcomeShownOnce("frodo.baggins.demo.rocks")
    }

    @Test
    fun withoutAName_welcomesAnyway() = runDesktopComposeUiTest(390, 800) {
        val state = newUser()
        show(state.copy(ownerSession = state.ownerSession?.copy(firstName = null)))
        onNodeWithText("Welcome home").assertExists()
    }

    @Test
    fun unreadFilter_hasNoWelcome() = runDesktopComposeUiTest(390, 800) {
        show(newUser().copy(filterByUnread = true, conversationsContent = ConversationListContentState.Empty))
        onNodeWithText("Invite a friend").assertDoesNotExist()
        onNodeWithText("No unread conversations").assertExists()
    }

    @Test
    fun wideWindow_unreadFilter_hasNoWelcome() = runDesktopComposeUiTest(1100, 720) {
        show(newUser().copy(filterByUnread = true, conversationsContent = ConversationListContentState.Empty))
        onNodeWithText("Invite a friend").assertDoesNotExist()
        onNodeWithText("Select a conversation").assertExists()
    }

    @Test
    fun wideWindow_typingASearch_hasNoWelcome() = runDesktopComposeUiTest(1100, 720) {
        show(newUser(), searchText = "sam")
        onNodeWithText("Invite a friend").assertDoesNotExist()
        onNodeWithText("Select a conversation").assertExists()
    }

    @Test
    fun wideWindow_archivedChats_haveNoWelcome() = runDesktopComposeUiTest(1100, 720) {
        show(newUser().copy(showArchived = true))
        onNodeWithText("Invite a friend").assertDoesNotExist()
        onNodeWithText("Select a conversation").assertExists()
    }

    @Test
    fun emptyList_welcomesInsteadOfSayingNothingIsUnread() = runDesktopComposeUiTest(390, 800) {
        show(newUser().copy(activeConversations = persistentListOf(), conversationsContent = ConversationListContentState.Empty))
        onNodeWithText("Invite a friend").assertExists()
        onNodeWithText("No unread conversations").assertDoesNotExist()
    }

    @Test
    fun someoneWithAChat_seesTheListAsBefore() = runDesktopComposeUiTest(1100, 720) {
        val state = newUser()
        show(state.copy(activeConversations = persistentListOf(noteToSelf, conversationRow("Sam"))))
        onNodeWithText("Invite a friend").assertDoesNotExist()
        onNodeWithText("Select a conversation").assertExists()
    }
}
