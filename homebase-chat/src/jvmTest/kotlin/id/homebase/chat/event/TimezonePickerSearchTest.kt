package id.homebase.chat.event

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class TimezonePickerSearchTest {
    @Test
    fun typingASearchFiltersTheZones() = runDesktopComposeUiTest(411, 820) {
        setContent { TimezonePickerSheet(currentZoneId = "UTC", onPick = {}, onDismiss = {}) }
        onNodeWithText("Suggested").assertExists()
        onNodeWithText("Search city or zone").assertExists()
        onNode(hasSetTextAction()).performTextInput("Oslo")
        waitForIdle()
        onNodeWithText("Suggested").assertDoesNotExist()
        onNodeWithText("Search city or zone").assertDoesNotExist()
        onNode(hasText("Oslo") and !hasSetTextAction()).assertExists()
    }
}
