package id.homebase.core.ui.screens.nudge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.updater.UpdatePrompt
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class AppUpdatePromptTest {
    private var updated = 0
    private var putOff = 0

    @Test
    fun theDialogOffersLaterAndTheRequiredOneDoesNot() = runComposeUiTest {
        var prompt by mutableStateOf(UpdatePrompt.Dialog)
        setContent { MaterialTheme { AppUpdateDialog(prompt, starting = false, onUpdate = { updated++ }, onLater = { putOff++ }) } }
        onNodeWithText("Time to update Homebase").assertIsDisplayed()
        onNodeWithText("Later").performClick()
        assertEquals(1, putOff)

        prompt = UpdatePrompt.Required
        onNodeWithText("Update required").assertIsDisplayed()
        onNodeWithText("Later").assertDoesNotExist()
        onNodeWithText("Update now").performClick()
        assertEquals(1, updated)
    }

    @Test
    fun theOtherPromptsShowNoDialog() = runComposeUiTest {
        var prompt by mutableStateOf(UpdatePrompt.None)
        setContent { MaterialTheme { AppUpdateDialog(prompt, starting = false, onUpdate = {}, onLater = {}) } }
        for (other in listOf(UpdatePrompt.None, UpdatePrompt.Strip, UpdatePrompt.Card)) {
            prompt = other
            waitForIdle()
            onNodeWithText("Update now").assertDoesNotExist()
        }
    }

    @Test
    fun theCardUpdatesOrWaitsAndCannotStartTwice() = runComposeUiTest {
        var starting by mutableStateOf(false)
        setContent { MaterialTheme { AppUpdateCard(visible = true, starting = starting, onUpdate = { updated++ }, onLater = { putOff++ }) } }
        onNodeWithText("You're missing fixes").assertIsDisplayed()
        onNodeWithText("Update now").performClick()
        onNodeWithText("Later").performClick()
        assertEquals(1 to 1, updated to putOff)
        starting = true
        onNodeWithText("Starting…").assertIsNotEnabled()
        onNodeWithText("Later").assertIsNotEnabled()
    }
}
