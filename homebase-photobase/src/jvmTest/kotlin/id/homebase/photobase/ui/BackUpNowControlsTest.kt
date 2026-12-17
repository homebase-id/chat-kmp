package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class BackUpNowControlsTest {
    @Test
    fun theKeepOpenEntrySitsUnderBackUpNowAndOpensTheKeepOpenScreen() = runComposeUiTest {
        var opened = 0
        setContent { HomebaseTheme { Column { BackUpNowControls(canStartBackup = true, onBackUpNow = {}, onOpenKeepOpen = { opened++ }) } } }

        onNodeWithTag("backupStatusBackUpNow").assertIsDisplayed()
        onNodeWithTag("backupKeepOpen").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }
}
