package id.homebase.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import co.touchlab.kermit.Logger
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.JvmFileOperationsProvider
import java.awt.Desktop
import kotlinx.io.files.Path

private const val TAG = "getUriHandler"

@Composable
actual fun getUriHandler(): FileSystemHandler = remember { JvmFileSystemHandler() }

internal class JvmFileSystemHandler(
    albumSaver: AlbumSaver = JvmAlbumSaver(),
    fileOps: FileOperationsProvider = JvmFileOperationsProvider(),
) : FileSystemHandler {
    private val saver = FileSaver(albumSaver, fileOps)

    override fun openUrl(url: String, onError: (Throwable) -> Unit) {
        try {
            // The OS fallback in openSystemBrowser can't report a failure, so catch a scheme-less URL here.
            require(hasUrlScheme(url)) { "No scheme in URL: $url" }
            BrowserUtils.openSystemBrowser(url, enableClipboardFallback = false)
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to open URL: ${e.message}" }
            onError(e)
        }
    }

    override fun editFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {
        TODO("Not yet implemented")
    }

    // Desktop opens the system browser either way; openUrl reports a failure where InAppBrowser's clipboard fallback wouldn't.
    override fun openPreparedUrlInApp(prepared: Any?, url: String, onError: (Throwable) -> Unit) =
        openPreparedUrl(prepared, url, onError)

    override fun openFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {
        try {
            val javaFile = java.io.File(file.toString())
            if (Desktop.isDesktopSupported()) {
                val desktop = Desktop.getDesktop()
                if (desktop.isSupported(Desktop.Action.OPEN)) {
                    desktop.open(javaFile)
                } else {
                    onError(Exception("Desktop open action not supported"))
                }
            } else {
                onError(Exception("Desktop not supported"))
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to open file: ${e.message}" }
            onError(e)
        }
    }

    override fun openFileBrowser(file: Path, onError: (Throwable) -> Unit) {
        try {
            val javaFile = java.io.File(file.toString())
            if (Desktop.isDesktopSupported()) {
                val desktop = Desktop.getDesktop()

                // Try to open the parent directory and select the file
                if (desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
                    desktop.browseFileDirectory(javaFile)
                } else if (desktop.isSupported(Desktop.Action.OPEN)) {
                    // Fallback: open the parent directory
                    val parentDir = javaFile.parentFile
                    if (parentDir != null && parentDir.exists()) {
                        desktop.open(parentDir)
                    } else {
                        onError(Exception("Parent directory not found"))
                    }
                } else {
                    onError(Exception("Desktop browse/open action not supported"))
                }
            } else {
                onError(Exception("Desktop not supported"))
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to open file browser: ${e.message}" }
            onError(e)
        }
    }

    override fun shareFile(file: Path, onError: (Throwable) -> Unit) {
        saveFile(file, suggestedName = java.io.File(file.toString()).name, deleteAfter = false, onSuccess = {}, onError = onError)
    }

    override fun saveFile(
        file: Path,
        suggestedName: String,
        deleteAfter: Boolean,
        onSuccess: (String) -> Unit,
        onError: (Throwable) -> Unit,
    ) = saver.save(file, suggestedName, deleteAfter, onSuccess, onError)

    override fun offerRefused(refused: AlbumSaveResult.Refused, onError: (Throwable) -> Unit) =
        saver.offerRefused(refused, onError)

    override fun shareText(text: String, onError: (Throwable) -> Unit, onCopied: () -> Unit) {
        try {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard
                .setContents(java.awt.datatransfer.StringSelection(text), null)
            onCopied()
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to copy text: ${e.message}" }
            onError(e)
        }
    }

    override fun openAppStore(onError: (Throwable) -> Unit) {
        TODO("Not yet implemented")
    }
}
