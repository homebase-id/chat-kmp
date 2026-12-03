package id.homebase.core.util

import id.homebase.api.file.nsFileUrl
import id.homebase.api.file.plainFilePath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import id.homebase.api.file.IOSFileOperationsProvider
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.CoreGraphics.CGRectGetMidX
import platform.CoreGraphics.CGRectGetMidY
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentInteractionController
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowLevelNormal
import platform.UIKit.popoverPresentationController

private var shownInteractionController: UIDocumentInteractionController? = null

@Composable
actual fun getUriHandler(): FileSystemHandler {
    val fileOps = remember { IOSFileOperationsProvider() }
    return object : FileSystemHandler {
        private val saver = FileSaver(IosAlbumSaver, fileOps, ShareSheetFallback(fileOps) { path, onError -> shareFile(path, onError) })

        override fun openUrl(url: String, onError: (Throwable) -> Unit) {
            val nsUrl = NSURL.URLWithString(url) ?: return onError(IllegalArgumentException("Not a URL: $url"))
            UIApplication.sharedApplication.openURL(nsUrl, emptyMap<Any?, String>()) { success ->
                if (!success) {
                    onError(Exception("Failed to open URL: $url"))
                }
            }
        }

        override fun editFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {
            TODO("Not yet implemented")
        }

        @OptIn(ExperimentalForeignApi::class)
        override fun openFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {
            try {
                val fileUrl = nsFileUrl(file.toString())
                val interactionController = UIDocumentInteractionController.interactionControllerWithURL(fileUrl)
                // UIKit holds the controller weakly: released mid-menu, the menu goes with it. The next open replaces it.
                shownInteractionController = interactionController
                val rootVC = UIApplication.sharedApplication.keyWindow?.rootViewController

                if (rootVC != null) {
                    val success = interactionController.presentOpenInMenuFromRect(
                        rect = rootVC.view.bounds, inView = rootVC.view, animated = true
                    )
                    if (!success) {
                        onError(Exception("Failed to present open in menu"))
                    }
                } else {
                    onError(Exception("Root View Controller not found"))
                }
            } catch (e: Exception) {
                onError(e)
            }
        }

        override fun openFileBrowser(file: Path, onError: (Throwable) -> Unit) {
            TODO("Not yet implemented")
        }

        @OptIn(ExperimentalForeignApi::class)
        override fun shareFile(file: Path, onError: (Throwable) -> Unit) =
            shareFile(file, text = null, onError = onError)

        @OptIn(ExperimentalForeignApi::class)
        override fun shareFile(file: Path, text: String?, onError: (Throwable) -> Unit) {
            try {
                val filePath = file.toString()
                if (!NSFileManager.defaultManager.fileExistsAtPath(plainFilePath(filePath))) {
                    onError(Exception("Share file not found at $filePath"))
                    return
                }
                val fileUrl = nsFileUrl(filePath)
                // The caption rides as a second activity item; each share target
                // decides whether to use it. Photos/Messages combine file + text
                // cleanly; others may ignore the string.
                val activityItems = if (!text.isNullOrBlank()) {
                    listOf(fileUrl, text)
                } else {
                    listOf(fileUrl)
                }
                val activityVC = UIActivityViewController(
                    activityItems = activityItems, applicationActivities = null
                )
                activityVC.completionWithItemsHandler =
                    { _, _, _, error ->
                        if (error != null) {
                            onError(Exception(error.localizedDescription))
                        }
                    }
                val rootVC = UIApplication.sharedApplication.keyWindow?.rootViewController
                if (rootVC != null) {
                    rootVC.presentSheet(activityVC)
                } else {
                    onError(Exception("Unable to present share sheet"))
                }
            } catch (e: Exception) {
                onError(e)
            }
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
                val activityVC = UIActivityViewController(
                    activityItems = listOf(text), applicationActivities = null
                )
                UIApplication.sharedApplication.keyWindow?.rootViewController?.presentSheet(activityVC)
            } catch (e: Exception) {
                onError(e)
            }
        }

        override fun openAppStore(onError: (Throwable) -> Unit) {
            TODO("Not yet implemented")
        }
    }
}

private var shareWindow: UIWindow? = null

// Over the app's window a popover-style share sheet also hands the tap that dismisses it to the views underneath, so it gets a window of its own.
// On iPad it is a popover, and presenting one without an anchor throws.
@OptIn(ExperimentalForeignApi::class)
private fun UIViewController.presentSheet(sheet: UIActivityViewController) {
    val appWindow = view.window
    val scene = appWindow?.windowScene
    if (scene == null) {
        sheet.anchorTo(view)
        presentViewController(sheet, animated = true, completion = null)
        return
    }
    val window = UIWindow(windowScene = scene)
    val host = UIViewController()
    host.view.backgroundColor = UIColor.clearColor
    window.rootViewController = host
    window.windowLevel = UIWindowLevelNormal + 1
    val previous = sheet.completionWithItemsHandler
    sheet.completionWithItemsHandler = { type, completed, items, error ->
        previous?.invoke(type, completed, items, error)
        window.hidden = true
        if (shareWindow === window) shareWindow = null
        appWindow.makeKeyWindow()
    }
    shareWindow = window
    window.makeKeyAndVisible()
    sheet.anchorTo(host.view)
    host.presentViewController(sheet, animated = true, completion = null)
}

@OptIn(ExperimentalForeignApi::class)
private fun UIActivityViewController.anchorTo(view: UIView) {
    popoverPresentationController?.let { popover ->
        popover.sourceView = view
        popover.sourceRect = CGRectMake(CGRectGetMidX(view.bounds), CGRectGetMidY(view.bounds), 0.0, 0.0)
        popover.permittedArrowDirections = 0uL
    }
}
