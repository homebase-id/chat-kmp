package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.filesync_folder_empty
import id.homebase.resources.filesync_sign_in_again_files
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class FilesyncLockedDriveTest {

    private fun failedBody(onRetry: (() -> Unit)?, retries: Int) = runComposeUiTest {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                FilesyncListBody(
                    isEmpty = true,
                    isLoading = false,
                    loadFailed = true,
                    failedMessage = MR.string.filesync_sign_in_again_files,
                    emptyMessage = MR.string.filesync_folder_empty,
                    onRetry = onRetry,
                ) { Text("files") }
            }
        }
        onNodeWithText("Your files will show here once you've signed in again.").assertIsDisplayed()
        onAllNodesWithText("Try again").assertCountEquals(retries)
    }

    @Test
    fun aFailureThatTryingAgainCannotHelpOffersNoRetry() = failedBody(onRetry = null, retries = 0)

    @Test
    fun anyOtherFailureOffersTheRetry() = failedBody(onRetry = {}, retries = 1)
}
