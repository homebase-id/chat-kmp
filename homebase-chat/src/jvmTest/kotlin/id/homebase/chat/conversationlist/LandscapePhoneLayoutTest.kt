package id.homebase.chat.conversationlist

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class LandscapePhoneLayoutTest {
    private fun androidx.compose.ui.test.ComposeUiTest.showChatTab() = setContent {
        HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
            ConversationListUi(
                snackbarHostState = remember { SnackbarHostState() },
                uiState = ConversationListUiState(),
                messagesUiState = MessageListUiState(),
                archivedConversationsUiState = ArchivedConversationsUiState(),
                conversationSearchTextFieldState = rememberTextFieldState(),
                messageInputTextFieldState = rememberRichTextState(),
                messagesSearchTextState = rememberTextFieldState(),
                onUiAction = {},
                onNavigateToSettingsScreen = {},
            )
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.save(name: String) {
        val dir = File("build/landscape-shots").apply { mkdirs() }
        ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
    }

    @Test
    fun landscapePhoneShowsOnePaneWithoutTheEmptyDetail() = runDesktopComposeUiTest(852, 393) {
        showChatTab()
        onNodeWithText("Select a conversation").assertDoesNotExist()
        save("phone-landscape")
    }

    @Test
    fun tabletShowsTheEmptyDetailPane() = runDesktopComposeUiTest(1024, 768) {
        showChatTab()
        onNodeWithText("Select a conversation").assertExists()
        save("tablet")
    }
}
