package id.homebase.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import id.homebase.api.file.WebFileOperationsProvider
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import id.homebase.api.file.readWebFileBytes
import id.homebase.api.util.toBlobObjectUrl
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlin.js.Promise
import kotlinx.io.files.Path

@Composable
actual fun getUriHandler(): FileSystemHandler {
    val fileOps = remember { WebFileOperationsProvider() }
    val saver = remember { FileSaver(WebAlbumSaver, fileOps) }
    return object : FileSystemHandler {
        override fun openUrl(url: String, onError: (Throwable) -> Unit) {
            runCatching {
                // window.open resolves a scheme-less URL against the app's own origin instead of failing.
                require(hasUrlScheme(url)) { "No scheme in URL: $url" }
                window.open(url, "_blank") ?: error("The browser blocked opening $url")
            }.onFailure(onError)
        }

        override fun prepareOpenUrl(): Any? = if (openBlankPopup()) Unit else null

        override fun openPreparedUrl(prepared: Any?, url: String, onError: (Throwable) -> Unit) {
            if (prepared == null) return openUrl(url, onError)
            runCatching {
                require(hasUrlScheme(url)) { "No scheme in URL: $url" }
                check(navigatePopup(url)) { "Prepared popup was closed" }
            }.onFailure { e ->
                closePopup()
                onError(e)
            }
        }

        override fun openPreparedUrlInApp(prepared: Any?, url: String, onError: (Throwable) -> Unit) =
            openPreparedUrl(prepared, url, onError)

        override fun closePreparedUrl(prepared: Any?) {
            if (prepared != null) closePopup()
        }

        // The browser has no path-based filesystem; file edit/browse aren't supported on web.
        override fun editFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {}
        override fun openFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit) {
            runCatching { downloadWebFile(file, file.name) }.onFailure(onError)
        }
        override fun openFileBrowser(file: Path, onError: (Throwable) -> Unit) {}
        override fun shareFile(file: Path, onError: (Throwable) -> Unit) {}
        override val sharesFiles: Boolean get() = false
        override fun shareText(text: String, onError: (Throwable) -> Unit, onCopied: () -> Unit) {
            // Both browser calls start inside the tap: clipboard writes need its user activation.
            val native = canNativeShare()
            val pending = try {
                if (native) nativeShare(text) else copyToClipboard(text)
            } catch (e: Throwable) {
                return onError(e)
            }
            MainScope().launch {
                try {
                    pending.await<JsAny?>()
                    if (!native) onCopied()
                } catch (e: Throwable) {
                    onError(e)
                }
            }
        }
        override fun openAppStore(onError: (Throwable) -> Unit) {}

        override fun saveFile(
            file: Path,
            suggestedName: String,
            deleteAfter: Boolean,
            onSuccess: (String) -> Unit,
            onError: (Throwable) -> Unit,
        ) = saver.save(file, suggestedName, deleteAfter, onSuccess, onError)

        override fun offerRefused(refused: AlbumSaveResult.Refused, onError: (Throwable) -> Unit) =
            saver.offerRefused(refused, onError)
    }
}



internal fun downloadWebFile(file: Path, fileName: String) {
    val path = file.toString()
    val bytes = readWebFileBytes(path) ?: error("No decrypted file at $path")
    val mimeType = detectContentTypeFromExtensionOrHint(fileName)
    triggerBrowserDownload(bytes.toBlobObjectUrl(mimeType), fileName)
}

/*
 * The Path is into the in-memory FakeFileSystem the decrypt-on-demand flow wrote to
 * (MediaDownloadHandler), not something the browser can fetch — read the bytes back and hand them
 * to the user as a Blob object URL.
 */
internal fun triggerBrowserDownload(url: String, fileName: String): Unit = js(
    """{
        var a = document.createElement('a');
        a.href = url;
        a.download = fileName;
        a.style.display = 'none';
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        // Revoking in the same task cancels the download in Safari and Firefox.
        setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
    }"""
)

// --- Prepared-popup helpers: keep the Window reference in JS so it never crosses the WasmJs type bridge. ---

private fun openBlankPopup(): Boolean = js(
    """(function() {
        if (window.__hbPop) try { window.__hbPop.close(); } catch(e) {}
        var w = window.open('about:blank', '_blank');
        window.__hbPop = w;
        return w != null;
    })()"""
)

private fun navigatePopup(url: String): Boolean = js(
    """(function() {
        var w = window.__hbPop;
        window.__hbPop = null;
        if (!w) return false;
        w.location.replace(url);
        return true;
    })()"""
)

private fun closePopup(): Unit = js(
    """{
        var w = window.__hbPop;
        window.__hbPop = null;
        if (w) try { w.close(); } catch(e) {}
    }"""
)

private fun canNativeShare(): Boolean = js("typeof navigator !== 'undefined' && typeof navigator.share === 'function'")

// A dismissed share sheet rejects with AbortError; that is the person's choice, not a failure.
private fun nativeShare(text: String): Promise<JsAny?> =
    js("navigator.share({ text: text }).catch(function (e) { if (!e || e.name !== 'AbortError') throw e; })")

private fun copyToClipboard(text: String): Promise<JsAny?> = js("navigator.clipboard.writeText(text)")
