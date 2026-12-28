package id.homebase.chat.widget

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ConversationItemRightClickTest {
    private val row = conversationRow("Fellowship")
    private val back = BackProbe()

    private fun ComposeUiTest.showRow() = setContent {
        back.Install()
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                ConversationItem(
                    enrichedData = row,
                    onClick = {},
                    onArchiveClick = {},
                    onContactClick = {},
                    isSelected = false,
                )
            }
        }
    }

    @Test
    fun right_click_opens_the_row_menu() = runComposeUiTest {
        showRow()
        onAllNodes(hasText("Archive")).assertCountEquals(0)
        onNodeWithText("Fellowship").performMouseInput { rightClick() }
        waitForIdle()
        onAllNodes(hasText("Archive")).assertCountEquals(1)
    }

    @Test
    fun back_closes_the_row_menu_and_stays_on_the_list() = runComposeUiTest {
        showRow()
        onNodeWithText("Fellowship").performMouseInput { rightClick() }
        waitForIdle()
        runOnIdle { back.press() }
        waitForIdle()
        onAllNodes(hasText("Archive")).assertCountEquals(0)
        assertEquals(0, back.screenBacks)
    }
}
