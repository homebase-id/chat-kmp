package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.filesync_folder_empty
import id.homebase.resources.filesync_load_failed
import id.homebase.resources.filesync_locked
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A drive this device has no key for: every read fails the same way, so "Try again" can't help; signing in again does.
@OptIn(ExperimentalTestApi::class)
class FilesyncLockedDriveTest {

    @Test
    fun aFolderThatDidNotLoadIsLockedOutOnlyWhenTheDriveNeedsASignIn() {
        val failed = FilesyncUiState(loadFailed = true)
        assertFalse(failed.lockedOut)
        assertTrue(failed.copy(privateDrive = PrivateDriveState(needsSignIn = true)).lockedOut)
        assertFalse(FilesyncUiState(privateDrive = PrivateDriveState(needsSignIn = true)).lockedOut, "it loaded, or hasn't tried")
    }

    private fun bodyOffersRetry(locked: Boolean) = runComposeUiTest {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                FilesyncListBody(
                    isEmpty = true,
                    isLoading = false,
                    loadFailed = true,
                    failedMessage = if (locked) MR.string.filesync_locked else MR.string.filesync_load_failed,
                    emptyMessage = MR.string.filesync_folder_empty,
                    onRetry = if (locked) null else ({}),
                ) { Text("files") }
            }
        }
        onNodeWithText(if (locked) "Your files will show here once you've signed in again." else "Couldn't load this folder.").assertIsDisplayed()
        onAllNodesWithText("Try again").assertCountEquals(if (locked) 0 else 1)
    }

    @Test
    fun aLockedDriveSaysToSignInAndOffersNoRetry() = bodyOffersRetry(locked = true)

    @Test
    fun anyOtherFailureStillOffersTheRetry() = bodyOffersRetry(locked = false)
}
