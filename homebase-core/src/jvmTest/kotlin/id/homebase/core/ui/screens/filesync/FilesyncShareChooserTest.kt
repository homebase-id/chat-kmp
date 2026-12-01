package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.resources.MR
import id.homebase.resources.filesync_share_other
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FilesyncShareChooserTest {

    private fun ComposeUiTest.chooserWithEveryChoice() {
        val file = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)
        setContent {
            MaterialTheme { FilesyncShareSheet(FilesyncShareChoice(listOf(file), FilesyncShareTarget.entries), onShare = {}, onDismiss = {}) }
        }
    }

    // Other apps is the last choice, and only phones get it.
    private fun ComposeUiTest.assertTheLastChoiceCanBeReached() {
        onNodeWithText(runBlocking { getString(MR.string.filesync_share_other) }).performScrollTo().assertIsDisplayed()
    }

    // A phone on its side is the wide (dialog) branch at about 360 dp tall: every choice doesn't fit.
    @Test
    fun onAShortScreenTheLastChoiceCanBeReached() = runDesktopComposeUiTest(800, 360) {
        chooserWithEveryChoice()
        assertTheLastChoiceCanBeReached()
    }

    // Upright, the chooser is a bottom sheet that opens half-way, and the scroll now sits inside it: a swipe up
    // must still open the sheet all the way rather than be taken by the scroll.
    @Test
    fun onAnUprightPhoneASwipeUpOpensTheSheetToTheLastChoice() = runDesktopComposeUiTest(400, 700) {
        chooserWithEveryChoice()
        onAllNodes(isRoot()).onLast().performTouchInput { swipeUp(startY = bottom - 1f, endY = top + 1f) }
        waitForIdle()
        val last = onNodeWithText(runBlocking { getString(MR.string.filesync_share_other) }).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(last.size.height.toFloat(), last.boundsInRoot.height, "Other apps is cut off")
    }
}
