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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@OptIn(ExperimentalTestApi::class)
class AppUpdatePromptTest {
    private var updated = 0
    private var putOff = 0

    @Test
    fun theDialogOffersLaterAndTheRequiredOneDoesNot() = runComposeUiTest {
        var required by mutableStateOf(false)
        setContent { MaterialTheme { AppUpdateDialog(required, starting = false, onUpdate = { updated++ }, onLater = { putOff++ }) } }
        onNodeWithText("Time to update").assertIsDisplayed()
        onNodeWithText("Later").performClick()
        assertEquals(1, putOff)

        required = true
        onNodeWithText("Update required").assertIsDisplayed()
        onNodeWithText("Later").assertDoesNotExist()
        onNodeWithText("Update now").performClick()
        assertEquals(1, updated)
    }

    private fun shows(prompt: UpdatePrompt, topLevel: Boolean = true, dataUpgrade: Boolean = false, call: Boolean = false) =
        showsUpdateDialog(prompt, topLevel, dataUpgrade, call)

    @Test
    fun noDialogCoversACall() {
        for (prompt in UpdatePrompt.entries) assertFalse(shows(prompt, call = true))
    }

    @Test
    fun aRequiredUpdateShowsAnywhereAndBeforeTheDataUpgrade() {
        assertTrue(shows(UpdatePrompt.Required, topLevel = false, dataUpgrade = true))
    }

    @Test
    fun theDialogWithLaterWaitsForATabAndForTheDataUpgrade() {
        assertTrue(shows(UpdatePrompt.Dialog))
        assertFalse(shows(UpdatePrompt.Dialog, topLevel = false))
        assertFalse(shows(UpdatePrompt.Dialog, dataUpgrade = true))
        for (prompt in listOf(UpdatePrompt.None, UpdatePrompt.Strip, UpdatePrompt.Card)) assertFalse(shows(prompt))
    }

    @Test
    fun aTapWaitsForTheRequiredDialogButNotDuringACall() = runBlocking<Unit> {
        val prompts = MutableStateFlow(UpdatePrompt.Required)
        val call = MutableStateFlow(true)
        awaitNoRequiredUpdate(prompts, call)
        call.value = false
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { awaitNoRequiredUpdate(prompts, call) }
        yield()
        assertTrue(tap.isActive)
        prompts.value = UpdatePrompt.Strip
        tap.join()
    }

    @Test
    fun theCardUpdatesOrWaitsAndCannotStartTwice() = runComposeUiTest {
        var starting by mutableStateOf(false)
        setContent { MaterialTheme { AppUpdateCard(visible = true, starting = starting, onUpdate = { updated++ }, onLater = { putOff++ }) } }
        onNodeWithText("A new version is ready ✨").assertIsDisplayed()
        onNodeWithText("Update now").performClick()
        onNodeWithText("Later").performClick()
        assertEquals(1 to 1, updated to putOff)
        starting = true
        onNodeWithText("Starting…").assertIsNotEnabled()
        onNodeWithText("Later").assertIsNotEnabled()
    }
}
