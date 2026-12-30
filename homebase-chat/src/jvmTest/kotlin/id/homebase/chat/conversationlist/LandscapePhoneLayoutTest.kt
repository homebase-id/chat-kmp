package id.homebase.chat.conversationlist

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class LandscapePhoneLayoutTest {
    @Test
    fun landscapePhoneShowsOnePaneWithoutTheEmptyDetail() = runDesktopComposeUiTest(852, 393) {
        setContent { ChatTab(ConversationListUiState()) }
        onNodeWithText("Select a conversation").assertDoesNotExist()
        saveShot("landscape-shots", "phone-landscape")
    }

    @Test
    fun tabletShowsTheEmptyDetailPane() = runDesktopComposeUiTest(1024, 768) {
        setContent { ChatTab(ConversationListUiState()) }
        onNodeWithText("Select a conversation").assertExists()
        saveShot("landscape-shots", "tablet")
    }
}
