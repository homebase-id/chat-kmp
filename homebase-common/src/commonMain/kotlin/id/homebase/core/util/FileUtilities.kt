package id.homebase.core.util

import androidx.compose.runtime.Composable
import co.touchlab.kermit.Logger
import id.homebase.api.coroutines.supervisedScope
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.util.safeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

/**
 * The [FileSystemHandler] for the current platform, remembered for the composition. Each method reports failure through
 * its `onError` callback and never throws; a method a platform cannot do (see [FileSystemHandler]) does nothing.
 */
@Composable
expect fun getUriHandler(): FileSystemHandler

interface FileSystemHandler {
    /**
     * Every failed open calls [onError]: a URL with no scheme, one the platform can't parse, one no app can open, or a
     * window a browser blocks because no press opened it.
     * The default [onError] reports to [OpenUrlFailures] so the top-level UI can show a Snackbar; callers that show
     * their own error should pass a custom [onError].
     */
    fun openUrl(url: String, onError: (Throwable) -> Unit = { OpenUrlFailures.report() })

    /**
     * Opens a browser window synchronously, in the caller's gesture stack, before the final URL is
     * known. Returns a handle the caller passes to [openPreparedUrl] once the URL arrives, or to
     * [closePreparedUrl] to discard it. Non-web platforms return null and [openPreparedUrl] falls
     * back to [openUrl].
     *
     * Use when the URL is resolved by an async operation (e.g. a network fetch) that would cause
     * the browser's popup blocker to reject [openUrl].
     */
    fun prepareOpenUrl(): Any? = null

    /** Navigates a window opened by [prepareOpenUrl]. If [prepared] is null, delegates to [openUrl]. */
    fun openPreparedUrl(prepared: Any?, url: String, onError: (Throwable) -> Unit = { OpenUrlFailures.report() }) =
        openUrl(url, onError)

    /**
     * Like [openPreparedUrl], but with no prepared window the page opens in [InAppBrowser]. [onError]
     * runs whenever nothing opens, on every platform.
     */
    fun openPreparedUrlInApp(prepared: Any?, url: String, onError: (Throwable) -> Unit = { OpenUrlFailures.report() }) =
        InAppBrowser.open(url, onError)

    /** Closes a window opened by [prepareOpenUrl] without navigating it (e.g. the fetch failed). */
    fun closePreparedUrl(prepared: Any?) {}

    fun editFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit = {})
    /** Opens [file] in another app; web: downloads the file. iOS has no default app, so it always shows its Open In menu, whatever [showChooser]. */
    fun openFile(file: Path, showChooser: Boolean, onError: (Throwable) -> Unit = {})
    fun openFileBrowser(file: Path, onError: (Throwable) -> Unit = {})
    /**
     * Hands [file] to another app. Android and iOS show the system share sheet (on iPad a popover anchored
     * to the window); desktop has no share target, so it opens a Save As dialog for a copy; the web does nothing.
     * Callers that already offer Save should offer Share on Android and iOS only.
     */
    fun shareFile(file: Path, onError: (Throwable) -> Unit = {})

    /** False where [shareFile] does nothing (the web), so a Share that would fetch a file for it isn't offered. */
    val sharesFiles: Boolean get() = true

    /**
     * Share a file alongside a caption (e.g. a Moment's media + its
     * description). Single-file + text is the one multi-part share the OS
     * delivers reliably across target apps. Defaults to a file-only share so
     * platforms that don't carry text (Desktop/Web) degrade gracefully; Android
     * and iOS override to attach [text] when it's non-blank.
     */
    fun shareFile(file: Path, text: String?, onError: (Throwable) -> Unit = {}) =
        shareFile(file, onError)

    /**
     * Hands [text] to the person: the system share sheet on Android, iOS and a browser that has `navigator.share`;
     * otherwise (desktop, a browser without it) it is copied to the clipboard and [onCopied] runs so the caller can
     * say so. [onCopied] never runs when a share sheet opened.
     */
    fun shareText(text: String, onError: (Throwable) -> Unit = {}, onCopied: () -> Unit = {})
    fun openAppStore(onError: (Throwable) -> Unit = {})

    /**
     * Save [file] to the person's device storage (Downloads, Photos, ...) under [suggestedName] made [safeFileName].
     * [onSuccess] gets a readable location ("Downloads", "Photos") and [onError] a failure; a cancel gets neither. On
     * Android 9 without storage access the share sheet opens instead, with the file under its name in `share_outbound/`
     * (swept when the app returns); [onSuccess] doesn't run, and [onError] does if the sheet can't be opened.
     *
     * [deleteAfter]: [file] is the caller's to give away, and the save deletes it once done, whatever the outcome (for
     * the share sheet it's moved rather than copied). Otherwise [file] is never touched.
     */
    fun saveFile(
        file: Path,
        suggestedName: String,
        deleteAfter: Boolean,
        onSuccess: (String) -> Unit = {},
        onError: (Throwable) -> Unit = {},
    )

    /**
     * A save the album refused ([AlbumSaveResult.Refused]) offered another way without asking the album again, which
     * would only refuse it again: on Android 9 the share sheet, as for [saveFile]; elsewhere [onError] with the refusal.
     * [refused]'s file is the caller's to give away and is deleted once done.
     */
    fun offerRefused(refused: AlbumSaveResult.Refused, onError: (Throwable) -> Unit)
}

// App-lifetime: a save the person started finishes even if they leave the screen.
private val saveScope = supervisedScope("saveFile")

/**
 * What a save the album refused turns into, the one platform part of [FileSaver]. [giveAway]: the refused file is the
 * caller's to give away. Nothing may read it where it is afterwards, since the caller may delete it.
 */
internal fun interface RefusedSaveFallback {
    suspend fun offer(refused: AlbumSaveResult.Refused, giveAway: Boolean, onError: (Throwable) -> Unit)
}

/** Where an album never refuses a save the person asked for (desktop, web). */
internal object ReportRefusal : RefusedSaveFallback {
    override suspend fun offer(refused: AlbumSaveResult.Refused, giveAway: Boolean, onError: (Throwable) -> Unit) =
        onError(AlbumAccessDeniedException(refused.reason))
}

/**
 * Where an album refuses (Android 9 without storage access, iOS with Photos denied), the share sheet offers the file
 * instead, staged under its name in `share_outbound/` ([stageForShare]) and presented on [main].
 */
internal class ShareSheetFallback(
    private val fileOps: FileOperationsProvider,
    private val main: CoroutineDispatcher = Dispatchers.Main,
    private val share: (Path, onError: (Throwable) -> Unit) -> Unit,
) : RefusedSaveFallback {
    override suspend fun offer(refused: AlbumSaveResult.Refused, giveAway: Boolean, onError: (Throwable) -> Unit) {
        val staged = try {
            fileOps.stageForShare(refused.file, refused.name, giveAway)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = "saveFile") { "Failed to stage the file to share: ${e.message}" }
            onError(e)
            return
        }
        withContext(main) { share(Path(staged), onError) }
    }
}

/**
 * A person's save, the same on every platform: each [FileSystemHandler]'s [FileSystemHandler.saveFile] and
 * [FileSystemHandler.offerRefused] delegate here, and only [albumSaver] and [fallback] are the platform's.
 */
internal class FileSaver(
    private val albumSaver: AlbumSaver,
    private val fileOps: FileOperationsProvider,
    private val fallback: RefusedSaveFallback = ReportRefusal,
    private val scope: CoroutineScope = saveScope,
) {
    @OptIn(DelicateCoroutinesApi::class)
    fun save(file: Path, suggestedName: String, deleteAfter: Boolean, onSuccess: (String) -> Unit, onError: (Throwable) -> Unit) {
        // ATOMIC: once launched, the body (and so the delete in its finally) runs even if the scope is cancelled first.
        scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                // The callbacks run once the save has settled, so one that throws isn't taken for a failed save.
                val saved = try {
                    albumSaver.saveFile(file.sourcePath(), safeFileName(suggestedName), asked = true, fileOps)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Error) {
                    // Reported, so the person hears the save failed, then rethrown: an Error isn't an ordinary failure.
                    onError(e)
                    throw e
                } catch (e: Throwable) {
                    // Throwable, not Exception: a failed JS call on the web throws a JsException, which isn't one.
                    Logger.e(throwable = e, tag = "saveFile") { "Failed to save file: ${e.message}" }
                    onError(e)
                    return@launch
                }
                when (saved) {
                    is AlbumSaveResult.Saved -> onSuccess(saved.location)
                    AlbumSaveResult.Cancelled -> Unit
                    AlbumSaveResult.WriteFailed -> onError(IllegalStateException("Couldn't write $suggestedName"))
                    is AlbumSaveResult.Refused -> offer(saved, giveAway = deleteAfter, onError)
                }
            } finally {
                if (deleteAfter) fileOps.deleteQuietly(file.sourcePath())
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun offerRefused(refused: AlbumSaveResult.Refused, onError: (Throwable) -> Unit) {
        scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                offer(refused, giveAway = true, onError)
            } finally {
                fileOps.deleteQuietly(refused.file)
            }
        }
    }

    // A fallback that fails still tells the person, rather than leaving them with nothing.
    private suspend fun offer(refused: AlbumSaveResult.Refused, giveAway: Boolean, onError: (Throwable) -> Unit) {
        try {
            fallback.offer(refused, giveAway, onError)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = "saveFile") { "Offering a refused save failed: ${e.message}" }
            onError(e)
        }
    }
}

/**
 * [source] as a file called [name] in `share_outbound/`, swept when the app returns, for an app that reads it later:
 * moved there when [giveAway], copied otherwise (also when it can't be moved). A failed copy leaves nothing behind.
 */
suspend fun FileOperationsProvider.stageForShare(source: String, name: String, giveAway: Boolean): String {
    val target = createNamedShareOutboundPath(name)
    if (giveAway) moveOrCopy(source, target) else copy(source, target)
    return target
}

/** [source] moved to [target], or copied when it can't be moved. A failed copy leaves nothing behind. */
suspend fun FileOperationsProvider.moveOrCopy(source: String, target: String) {
    if (!moveFile(source, target)) copy(source, target)
}

private suspend fun FileOperationsProvider.copy(source: String, target: String) {
    try {
        writeStream(target, readFileAsFlow(source, COPY_CHUNK))
    } catch (e: Throwable) {
        deleteTempFile(target)
        throw e
    }
}

// Logged, not thrown, so a failed delete can't hide what the save itself threw.
fun FileOperationsProvider.deleteQuietly(path: String) {
    val deleted = runCatching { deleteTempFile(path) }
        .onFailure { Logger.e(throwable = it, tag = "saveFile") { "Deleting $path failed" } }
        .getOrDefault(true)
    if (!deleted) Logger.w(tag = "saveFile") { "Deleting $path failed" }
}

// kotlinx.io's Path collapses `content://` to `content:/`; the file providers need it back.
private fun Path.sourcePath(): String = toString().let { if (it.startsWith("content:/") && !it.startsWith("content://")) "content://${it.removePrefix("content:/")}" else it }

/** Emitted when [FileSystemHandler.openUrl] fails and the caller passed no [onError]. Collected in AppNavHost to
 *  show a Snackbar so the user knows the link didn't open. */
object OpenUrlFailures {
    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val failures: SharedFlow<Unit> = _failures.asSharedFlow()
    fun report() { _failures.tryEmit(Unit) }
}

private val urlScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

internal fun hasUrlScheme(url: String): Boolean = urlScheme.containsMatchIn(url)
