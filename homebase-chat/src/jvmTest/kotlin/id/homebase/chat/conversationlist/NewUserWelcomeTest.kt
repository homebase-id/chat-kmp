package id.homebase.chat.conversationlist

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.common.OdinId
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.widget.OfflineAvatarKoin
import id.homebase.chat.widget.conversationRow
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentListOf
import org.koin.compose.KoinIsolatedContext
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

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
        chatSyncCompleted = true,
    )

    private fun ComposeUiTest.show(state: ConversationListUiState, dark: Boolean = false) {
        setContent {
            KoinIsolatedContext(OfflineAvatarKoin) {
                HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                    ConversationListUi(
                        snackbarHostState = remember { SnackbarHostState() },
                        uiState = state,
                        messagesUiState = MessageListUiState(),
                        archivedConversationsUiState = ArchivedConversationsUiState(),
                        conversationSearchTextFieldState = rememberTextFieldState(),
                        messageInputTextFieldState = rememberRichTextState(),
                        messagesSearchTextState = rememberTextFieldState(),
                        onUiAction = {},
                        onNavigateToSettingsScreen = {},
                        onInviteFriend = { invited += it },
                        onAddContact = { added++ },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.save(name: String) {
        val dir = File("build/welcome-shots").apply { mkdirs() }
        ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
    }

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
    fun wideWindow_dark() = runDesktopComposeUiTest(1100, 720) {
        show(newUser(), dark = true)
        save("desktop-dark")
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
