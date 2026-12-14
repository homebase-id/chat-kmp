package id.homebase.photobase.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilExactlyOneExists
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.photobase.backup.LibraryAccess
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class LibraryAccessRowTest {
    @Test
    fun onceTheSystemWontAskATapOpensSettingsNeverAnotherRequest() {
        assertEquals(LibraryAccessTap.OpenSettings, libraryAccessTap(canAsk = false, deniedForGood = false, tapped = true))
        assertEquals(LibraryAccessTap.OpenSettings, libraryAccessTap(canAsk = true, deniedForGood = true, tapped = true))
    }

    @Test
    fun whileTheSystemCanAskATapAsks() {
        assertEquals(LibraryAccessTap.Ask, libraryAccessTap(canAsk = true, deniedForGood = false, tapped = true))
        assertEquals(LibraryAccessTap.Ask, libraryAccessTap(canAsk = true, deniedForGood = false, tapped = false))
    }

    @Test
    fun anAutomaticRequestNeverOpensSettings() {
        assertEquals(null, libraryAccessTap(canAsk = false, deniedForGood = false, tapped = false))
    }

    @Test
    fun somePhotosOnlyAndNoPromptLeftSaysWhatToDoAndOffersSettings() = runComposeUiTest {
        setContent { HomebaseTheme { LibraryAccessRow(LibraryAccess.Limited, canAsk = false) {} } }

        waitUntilExactlyOneExists(hasText("Homebase can see only the photos you picked.", substring = true))
        waitUntilExactlyOneExists(hasText("Open Settings"))
    }

    @Test
    fun somePhotosOnlyWithThePromptLeftOffersAllPhotos() = runComposeUiTest {
        setContent { HomebaseTheme { LibraryAccessRow(LibraryAccess.Limited, canAsk = true) {} } }

        waitUntilExactlyOneExists(hasText("Allow all photos"))
        onNodeWithTag("libraryAccessButton").assertExists()
    }
}
