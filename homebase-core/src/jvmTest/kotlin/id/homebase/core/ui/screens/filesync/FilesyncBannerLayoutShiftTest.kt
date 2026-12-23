package id.homebase.core.ui.screens.filesync

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.ui.screens.privatedrive.SignInAgainLauncher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class, ExperimentalUuidApi::class)
class FilesyncBannerLayoutShiftTest {

    @Test
    fun `a private-drive banner arriving after the first frame leaves the rows where they were`() =
        runSkikoComposeUiTest(size = Size(400f, 800f)) {
            val root = Uuid.random()
            val state = FilesyncUiState(path = listOf(FilesyncCrumb(root, "Files")))
                .withNodes(listOf(FilesyncNode(Uuid.random(), root, isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)))
                .arrange()
            var privateDrive by mutableStateOf(PrivateDriveState())
            val search = TextFieldState()
            val draft = TextFieldState()
            val snackbar = SnackbarHostState()
            val signIn = SignInAgainLauncher(launch = { true }, onCallback = {})
            setContent {
                MaterialTheme {
                    FilesyncCompactBrowser(
                        FilesyncBrowserScope(
                            uiState = state.copy(privateDrive = privateDrive),
                            uploads = emptyList(),
                            sharedUploads = emptyList(),
                            search = search,
                            commentDraft = draft,
                            snackbarHostState = snackbar,
                            actions = FilesyncBrowserActions(onAction = {}, onAskRestore = {}),
                            onUpload = {},
                            onFilesDropped = {},
                            onNewFolder = {},
                            places = FilesyncPlaces({}, {}, {}),
                            signIn = signIn,
                        ),
                    )
                }
            }
            val row = onNodeWithText("report.pdf")
            val before = row.getBoundsInRoot()

            privateDrive = PrivateDriveState(needsSignIn = true, offerMakePrivate = true)
            waitForIdle()

            onNodeWithText("zero knowledge encryption", substring = true).assertIsDisplayed()
            assertEquals(before, row.getBoundsInRoot())
        }
}
