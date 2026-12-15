package id.homebase.photobase.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilExactlyOneExists
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.photobase.backup.LibraryAccess
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LibraryAccessRowTest {
    @Test
    fun aTapOpensSettingsOnceTheSystemWontAskAndAsksWhileItCan() {
        assertTrue(libraryTapOpensSettings(canAsk = false, deniedForGood = false))
        assertTrue(libraryTapOpensSettings(canAsk = true, deniedForGood = true))
        assertFalse(libraryTapOpensSettings(canAsk = true, deniedForGood = false))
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
    }
}
