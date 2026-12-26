package id.homebase.chat.groupsettings

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import id.homebase.api.common.OdinId
import kotlin.test.Test
import kotlin.test.assertTrue

// A big group's heal lists a row per peer and file; OK is the only way out once it finishes.
@OptIn(ExperimentalTestApi::class)
class GroupSettingsHealSheetButtonTest {

    private fun SkikoComposeUiTest.showBigHeal() {
        val items = (1..30).map { i ->
            HealProgressItem(key = "row$i", kind = HealActionKind.GroupFile, peer = OdinId("peer$i.example.com"), state = HealProgressState.Done)
        }
        setContent {
            MaterialTheme {
                GroupSettingsSheets(
                    uiState = GroupSettingsUiState(isLoading = false, uiSheet = GroupSettingsUiSheet.HealProgress(items = items, finished = true)),
                    onUiAction = {},
                    onSheetClosed = {},
                )
            }
        }
        waitForIdle()
    }

    // boundsInRoot is what's left after clipping: a button cut by the sheet's edge shows less than it measures.
    private fun SkikoComposeUiTest.assertOkIsWholeAndShown() {
        val shown = onNodeWithTag(HEAL_PROGRESS_OK_TAG).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.height
        val minimum = with(density) { ButtonDefaults.MinHeight.toPx() }
        assertTrue(shown >= minimum, "${shown}px of OK is shown, under ${minimum}px")
    }

    private fun SkikoComposeUiTest.assertTheFirstAndLastRowsCanBeReached() {
        onNodeWithText("peer1.example.com", substring = true).assertIsDisplayed()
        onNodeWithText("peer30.example.com", substring = true).performScrollTo().assertIsDisplayed()
        assertOkIsWholeAndShown()
    }

    @Test
    fun theRowsSayWhatEachMemberIsSent() = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        val items = listOf(HealActionKind.TellGroup, HealActionKind.HealRequestGroupFile).map { kind ->
            HealProgressItem(key = kind.name, kind = kind, peer = OdinId("bo.example.com"), state = HealProgressState.Pending)
        }
        setContent {
            MaterialTheme {
                GroupSettingsSheets(
                    uiState = GroupSettingsUiState(isLoading = false, uiSheet = GroupSettingsUiSheet.HealProgress(items = items, finished = false)),
                    onUiAction = {},
                    onSheetClosed = {},
                )
            }
        }
        waitForIdle()
        onNodeWithText("Telling bo.example.com what the group looks like now").assertIsDisplayed()
        onNodeWithText("Asking bo.example.com to clean up their group file").assertIsDisplayed()
    }

    @Test
    fun aBigHealInAShortWindowLeavesOkWhole() = runSkikoComposeUiTest(size = Size(1024f, 420f)) {
        showBigHeal()
        assertOkIsWholeAndShown()
        assertTheFirstAndLastRowsCanBeReached()
    }

    @Test
    fun aBigHealOnAPhoneLeavesOkWhole() = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        showBigHeal()
        assertOkIsWholeAndShown()
        assertTheFirstAndLastRowsCanBeReached()
    }
}
