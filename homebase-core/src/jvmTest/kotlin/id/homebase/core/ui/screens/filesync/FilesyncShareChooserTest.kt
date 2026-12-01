package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test
import kotlin.uuid.Uuid

// filesync_share_other's English text: the last choice a phone gets.
private const val LAST_CHOICE = "Other apps"

@OptIn(ExperimentalTestApi::class)
class FilesyncShareChooserTest {

    // A phone on its side is the wide (dialog) branch at about 360 dp tall: every target doesn't fit.
    @Test
    fun onAShortScreenTheLastChoiceCanBeReached() = runDesktopComposeUiTest(800, 360) {
        val file = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)
        setContent {
            MaterialTheme { FilesyncShareSheet(FilesyncShareChoice(listOf(file), FilesyncShareTarget.entries), onShare = {}, onDismiss = {}) }
        }
        onNodeWithText(LAST_CHOICE).performScrollTo().assertIsDisplayed()
    }
}
