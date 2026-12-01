package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.resources.MR
import id.homebase.resources.filesync_share_other
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FilesyncShareChooserTest {

    // A phone on its side is the wide (dialog) branch at about 360 dp tall: every target doesn't fit.
    @Test
    fun onAShortScreenTheLastChoiceCanBeReached() = runDesktopComposeUiTest(800, 360) {
        val file = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)
        setContent {
            MaterialTheme { FilesyncShareSheet(FilesyncShareChoice(listOf(file), FilesyncShareTarget.entries), onShare = {}, onDismiss = {}) }
        }
        // Other apps is the last choice, and only phones get it.
        onNodeWithText(runBlocking { getString(MR.string.filesync_share_other) }).performScrollTo().assertIsDisplayed()
    }
}
