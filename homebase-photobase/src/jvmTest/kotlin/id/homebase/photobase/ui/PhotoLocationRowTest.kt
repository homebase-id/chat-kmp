package id.homebase.photobase.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.BackupStatus
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PhotoLocationRowTest {
    private val withheld = BackupSettingsUiState(settings = BackupSettings(enabled = true), status = BackupStatus(photoLocationsWithheld = true))

    @Test
    fun itShowsForAsLongAsLocationsAreWithheldAndItsButtonAsksForThem() = runComposeUiTest {
        var state by mutableStateOf(withheld)
        val actions = mutableListOf<BackupSettingsUiAction>()
        setContent { HomebaseTheme { PhotoLocationRow(state) { actions += it } } }

        onNodeWithTag(ROW).assertIsDisplayed()
        onNodeWithTag(BUTTON).assertIsEnabled().performClick()
        assertEquals(listOf<BackupSettingsUiAction>(BackupSettingsUiAction.IncludeLocations), actions)

        state = state.copy(locationRequestOpen = true)
        onNodeWithTag(BUTTON).assertIsNotEnabled()

        state = state.copy(status = state.status.copy(photoLocationsWithheld = false), locationRequestOpen = false)
        onNodeWithTag(ROW).assertDoesNotExist()
    }

    @Test
    fun itsSwitchTurnsTheWaitForLocationsOffAndOn() = runComposeUiTest {
        var state by mutableStateOf(withheld)
        val actions = mutableListOf<BackupSettingsUiAction>()
        setContent { HomebaseTheme { PhotoLocationRow(state) { actions += it } } }

        onNodeWithTag(SWITCH).assertIsOn().performClick()
        state = state.copy(settings = state.settings.copy(includeLocations = false))
        onNodeWithTag(SWITCH).assertIsOff().performClick()

        assertEquals(listOf<BackupSettingsUiAction>(BackupSettingsUiAction.SetIncludeLocations(false), BackupSettingsUiAction.SetIncludeLocations(true)), actions)
    }

    @Test
    fun withBackupOffThereIsNothingToWarnAbout() = runComposeUiTest {
        setContent { HomebaseTheme { PhotoLocationRow(withheld.copy(settings = BackupSettings(enabled = false))) {} } }

        onNodeWithTag(ROW).assertDoesNotExist()
    }

    private companion object {
        const val ROW = "photoLocationsWithheld"
        const val BUTTON = "includeLocations"
        const val SWITCH = "backupLocations"
    }
}
