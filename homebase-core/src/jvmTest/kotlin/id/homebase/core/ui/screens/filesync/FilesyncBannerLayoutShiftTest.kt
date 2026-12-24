package id.homebase.core.ui.screens.filesync

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.ui.screens.privatedrive.SignInAgainLauncher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class, ExperimentalUuidApi::class)
class FilesyncBannerLayoutShiftTest {

    private val root = Uuid.random()
    private val search = TextFieldState()
    private val draft = TextFieldState()
    private val snackbar = SnackbarHostState()
    private val signIn = SignInAgainLauncher(launch = { true }, onCallback = {})

    private fun file(name: String) = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = name, modifiedMs = 1, sizeBytes = 5)

    @Composable
    private fun Browser(nodes: List<FilesyncNode>, privateDrive: PrivateDriveState) {
        val state = FilesyncUiState(path = listOf(FilesyncCrumb(root, "Files"))).withNodes(nodes).arrange()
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

    private fun bannerArrives(nodes: List<FilesyncNode>, watched: List<String>) = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        var privateDrive by mutableStateOf(PrivateDriveState())
        setContent { Browser(nodes, privateDrive) }
        val before = watched.map { onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot() }

        privateDrive = PrivateDriveState(needsSignIn = true, offerMakePrivate = true)
        waitForIdle()

        onNodeWithText("zero knowledge encryption", substring = true).assertIsDisplayed()
        assertEquals(before, watched.map { onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot() })
    }

    @Test
    fun `a private-drive banner arriving after the first frame leaves the rows and the upload button where they were`() =
        bannerArrives(nodes = listOf(file("report.pdf")), watched = listOf("report.pdf", "Upload files"))

    @Test
    fun `a private-drive banner arriving after the first frame leaves an empty folder's message where it was`() =
        bannerArrives(nodes = emptyList(), watched = listOf("This folder is empty"))

    @Test
    fun `a list scrolled to its end above the banners is back in the same place after navigating away`() = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        val nodes = List(40) { file("file ${it + 10}.pdf") }
        var shown by mutableStateOf(true)
        setContent {
            // As the back stack keeps a screen's saved state while another screen is on top.
            val holder = rememberSaveableStateHolder()
            if (shown) holder.SaveableStateProvider("filesync") { Browser(nodes, PrivateDriveState(needsSignIn = true, offerMakePrivate = true)) }
        }
        onNode(hasScrollToIndexAction()).performScrollToIndex(nodes.size)
        waitForIdle()
        val before = onNodeWithText("file 49.pdf", useUnmergedTree = true).getBoundsInRoot()

        shown = false
        waitForIdle()
        shown = true
        waitForIdle()

        assertEquals(before, onNodeWithText("file 49.pdf", useUnmergedTree = true).getBoundsInRoot())
    }
}
