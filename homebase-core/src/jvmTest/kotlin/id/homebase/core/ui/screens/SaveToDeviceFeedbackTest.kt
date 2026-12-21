package id.homebase.core.ui.screens

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.ui.screens.filesync.FilesyncEventsEffect
import id.homebase.core.ui.screens.filesync.FilesyncUiEvent
import id.homebase.core.ui.screens.vault.VaultEventsEffect
import id.homebase.core.ui.screens.vault.VaultUiEvent
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.FileSystemHandler
import kotlinx.coroutines.flow.flowOf
import kotlinx.io.files.Path
import kotlin.test.Test

/** Vault's and Drive's Save to the device say where the file went, or why it didn't save. */
@OptIn(ExperimentalTestApi::class)
class SaveToDeviceFeedbackTest {

    private class Saver(private val outcome: Result<String>) : FileSystemHandler {
        override fun saveFile(file: Path, suggestedName: String, deleteAfter: Boolean, onSuccess: (String) -> Unit, onError: (Throwable) -> Unit) {
            outcome.fold(onSuccess, onError)
        }
        override fun openUrl(url: String, onError: (Throwable) -> Unit) = Unit
        override fun editFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) = Unit
        override fun openFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) = Unit
        override fun openFileBrowser(file: Path, onError: (Throwable) -> Unit) = Unit
        override fun shareFile(file: Path, onError: (Throwable) -> Unit) = Unit
        override fun shareText(text: String, onError: (Throwable) -> Unit, onCopied: () -> Unit) = Unit
        override fun openAppStore(onError: (Throwable) -> Unit) = Unit
        override fun offerRefused(refused: AlbumSaveResult.Refused, onError: (Throwable) -> Unit) = Unit
    }

    private val saved = Result.success("Downloads")
    private val failed = Result.failure<String>(IllegalStateException("disk full"))

    @Composable
    private fun Vault(outcome: Result<String>) {
        val snackbar = remember { SnackbarHostState() }
        VaultEventsEffect(
            flowOf(VaultUiEvent.SaveFileReady("/tmp/passport.pdf", "passport.pdf")),
            snackbar,
            onError = {},
            onNavigateToWebDrop = {},
            onNavigateToNoteEditor = { _, _ -> },
            onNavigateToCropper = {},
            onNavigateToDrawer = {},
            fileSystemHandler = Saver(outcome),
        )
        SnackbarHost(snackbar)
    }

    @Composable
    private fun Drive(outcome: Result<String>) {
        val snackbar = remember { SnackbarHostState() }
        FilesyncEventsEffect(
            flowOf(FilesyncUiEvent.SaveFile("/tmp/report.pdf", "report.pdf")),
            snackbar,
            onPreviewGone = {},
            fileSystemHandler = Saver(outcome),
        )
        SnackbarHost(snackbar)
    }

    @Test
    fun vaultSaysSavedToWhere() = runDesktopComposeUiTest {
        setContent { Vault(saved) }
        onNodeWithText("Saved to Downloads").assertIsDisplayed()
    }

    @Test
    fun vaultSaysWhyASaveFailed() = runDesktopComposeUiTest {
        setContent { Vault(failed) }
        onNodeWithText("Failed to save: disk full").assertIsDisplayed()
    }

    @Test
    fun driveSaysSavedToWhere() = runDesktopComposeUiTest {
        setContent { Drive(saved) }
        onNodeWithText("Saved to Downloads").assertIsDisplayed()
    }

    @Test
    fun driveSaysWhyASaveFailed() = runDesktopComposeUiTest {
        setContent { Drive(failed) }
        onNodeWithText("Failed to save: disk full").assertIsDisplayed()
    }
}
