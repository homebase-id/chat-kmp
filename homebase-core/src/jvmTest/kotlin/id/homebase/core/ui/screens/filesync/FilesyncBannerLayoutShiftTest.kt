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

    private fun bannerArrives(nodes: List<FilesyncNode>, watched: List<String>) = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        val root = Uuid.random()
        val state = FilesyncUiState(path = listOf(FilesyncCrumb(root, "Files"))).withNodes(nodes).arrange()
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
        val before = watched.map { onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot() }

        privateDrive = PrivateDriveState(needsSignIn = true, offerMakePrivate = true)
        waitForIdle()

        onNodeWithText("zero knowledge encryption", substring = true).assertIsDisplayed()
        assertEquals(before, watched.map { onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot() })
    }

    @Test
    fun `a private-drive banner arriving after the first frame leaves the rows and the upload button where they were`() =
        bannerArrives(
            nodes = listOf(FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)),
            watched = listOf("report.pdf", "Upload files"),
        )

    @Test
    fun `a private-drive banner arriving after the first frame leaves an empty folder's message where it was`() =
        bannerArrives(nodes = emptyList(), watched = listOf("This folder is empty"))
}
