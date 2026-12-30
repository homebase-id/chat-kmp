package id.homebase.chat.conversationlist

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO

@Composable
internal fun ChatTab(
    state: ConversationListUiState,
    dark: Boolean = false,
    searchText: String = "",
    onInviteFriend: (String) -> Unit = {},
    onAddContact: () -> Unit = {},
) {
    HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
        ConversationListUi(
            snackbarHostState = remember { SnackbarHostState() },
            uiState = state,
            messagesUiState = MessageListUiState(),
            archivedConversationsUiState = ArchivedConversationsUiState(),
            conversationSearchTextFieldState = rememberTextFieldState(searchText),
            messageInputTextFieldState = rememberRichTextState(),
            messagesSearchTextState = rememberTextFieldState(),
            onUiAction = {},
            onNavigateToSettingsScreen = {},
            onInviteFriend = onInviteFriend,
            onAddContact = onAddContact,
        )
    }
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.saveShot(folder: String, name: String) {
    val dir = File("build/$folder").apply { mkdirs() }
    ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
}
