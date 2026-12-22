package id.homebase.core.ui.screens.feed.widget

import id.homebase.core.util.failureText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.SnackbarHostState
import co.touchlab.kermit.Logger
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.scratchDir
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.filePreviewKind
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.receivedSaveName
import id.homebase.core.util.saveWritten
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.showSavedTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import kotlin.uuid.Uuid
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.widget.DocumentMediaItem
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.mediaSource
import id.homebase.core.image.HomebaseImageData

internal fun PayloadDescriptor.isFeedFile(): Boolean = !isVisualMedia() && !isAudio()

internal fun PayloadDescriptor.feedFileName(): String =
    filename() ?: appContent()?.takeIf { it.isNotBlank() } ?: key

// A PDF is always previewable: where the viewer is missing (web) it offers Download.
internal fun PayloadDescriptor.feedFilePreviewKind(): FilePreviewKind? =
    filePreviewKind(contentType, feedFileName(), bytesWritten)
        ?: FilePreviewKind.Pdf.takeIf { contentType == "application/pdf" }

internal fun FeedPostItem.payloadKeyHeader(payload: PayloadDescriptor): KeyHeader =
    payload.iv?.let { KeyHeader(iv = it.bytes, aesKey = keyHeader.aesKey) } ?: KeyHeader.empty()

internal val LocalFeedSnackbar = staticCompositionLocalOf<SnackbarHostState?> { null }

@Composable
internal fun rememberFeedFileSaver(): (FeedPostItem, PayloadDescriptor) -> Unit {
    val koin = getKoin()
    val fileSystemHandler = getUriHandler()
    val snackbar = LocalFeedSnackbar.current
    val scope = rememberCoroutineScope()
    return remember(koin, fileSystemHandler, snackbar) {
        { post, payload ->
            scope.launch {
                try {
                    val payloadReader = koin.get<PayloadReader>()
                    val fileOps = koin.get<FileOperationsProvider>()
                    val albumSaver = koin.get<AlbumSaver>()
                    val source = post.mediaSource()
                    val name = payload.receivedSaveName(post.userDateMs)
                    val scratch = "${fileOps.scratchDir(AppCacheDirs.DOWNLOADS)}/${Uuid.random().toString().take(8)}_$name"
                    when (
                        val saved = albumSaver.saveWritten(name, scratch, fileOps) { path ->
                            payloadReader.toFile(
                                at = PayloadLocation.of(source.driveId, post.fileId, source.peer),
                                key = payload.key,
                                keyHeader = post.payloadKeyHeader(payload),
                                outputPath = path,
                                cache = false,
                            )
                        }
                    ) {
                        is AlbumSaveResult.Saved -> snackbar?.showSavedTo(saved.location)
                        is AlbumSaveResult.Refused -> fileSystemHandler.offerRefused(
                            saved,
                            onError = { e -> scope.launch { snackbar?.showSaveFailed(e.failureText()) } },
                        )
                        AlbumSaveResult.Cancelled -> Unit
                        AlbumSaveResult.WriteFailed -> snackbar?.showSaveFailed(null)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(throwable = e, tag = "FeedFileSave") { "save failed key=${payload.key}" }
                    snackbar?.showSaveFailed(e.failureText())
                }
            }
        }
    }
}

@Composable
internal fun FeedFileRows(
    post: FeedPostItem,
    files: List<PayloadDescriptor>,
    onFileClick: (PayloadDescriptor) -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = post.mediaSource()
    val save = rememberFeedFileSaver()
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        files.forEach { payload ->
            key(payload.key) {
                val previewImageData = remember(post.fileId, source, payload) {
                    if (payload.thumbnails.isNullOrEmpty() && payload.previewThumbnail == null) {
                        null
                    } else {
                        HomebaseImageData.from(
                            driveId = source.driveId,
                            fileId = post.fileId,
                            descriptor = payload,
                            keyHeader = post.payloadKeyHeader(payload),
                            isEncrypted = post.isEncrypted,
                            peer = source.peer,
                        )
                    }
                }
                DocumentMediaItem(
                    payload = payload,
                    onDownloadClick = { save(post, payload) },
                    onLongPress = {},
                    onClick = { if (payload.feedFilePreviewKind() != null) onFileClick(payload) else save(post, payload) },
                    previewImageData = previewImageData,
                )
            }
        }
    }
}
