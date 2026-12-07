package id.homebase.photobase.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.BackupStatus
import kotlin.test.Test
import kotlin.test.assertEquals

// The status screen and the backup settings show this one row.
@OptIn(ExperimentalTestApi::class)
class PhotoLocationRowTest {
    private val withheld = BackupSettingsUiState(settings = BackupSettings(enabled = true), status = BackupStatus(photoLocationsWithheld = true))

    @Test
    fun itShowsForAsLongAsLocationsAreWithheldAndItsButtonAsksForThem() = runComposeUiTest {
        var state by mutableStateOf(withheld)
        val actions = mutableListOf<BackupSettingsUiAction>()
        setContent { HomebaseTheme { PhotoLocationRow(state) { actions += it } } }

        onNodeWithTag(ROW).assertIsDisplayed()
        onNode(hasClickAction()).assertIsEnabled().performClick()
        assertEquals(listOf<BackupSettingsUiAction>(BackupSettingsUiAction.IncludeLocations), actions)

        state = state.copy(locationRequestOpen = true)
        onNode(hasClickAction()).assertIsNotEnabled()

        state = state.copy(status = state.status.copy(photoLocationsWithheld = false), locationRequestOpen = false)
        onNodeWithTag(ROW).assertDoesNotExist()
    }

    @Test
    fun withBackupOffThereIsNothingToWarnAbout() = runComposeUiTest {
        setContent { HomebaseTheme { PhotoLocationRow(withheld.copy(settings = BackupSettings(enabled = false))) {} } }

        onNodeWithTag(ROW).assertDoesNotExist()
    }

    private companion object {
        const val ROW = "photoLocationsWithheld"
    }
}
