package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import co.touchlab.kermit.Logger
import id.homebase.api.client.payload.PayloadReader
import id.homebase.chat.conversationlist.FullScreenOverlay
import kotlinx.coroutines.CancellationException
import org.koin.compose.koinInject

@Composable
internal actual fun MotionClipPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    val payloadReader = koinInject<PayloadReader>()
    MotionClipFromBlobUrl(data, { payloadReader.mp4BlobUrl(data) }, modifier, onFirstFrame, onEnded, onError)
}

/** Owns the blob URL [fetch] makes, and revokes it. */
@Composable
internal fun MotionClipFromBlobUrl(
    key: Any,
    fetch: suspend () -> String?,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    var url by remember(key) { mutableStateOf<String?>(null) }

    LaunchedEffect(key) {
        try {
            val blobUrl = fetch()
            if (blobUrl == null) onError() else url = blobUrl
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "MotionClipPlayer: the clip couldn't be fetched" }
            onError()
        }
    }
    DisposableEffect(url) {
        // Captured: read at dispose time, the state already holds the URL that replaced this one.
        val owned = url
        onDispose { owned?.let(::revokeObjectUrlJs) }
    }

    url?.let { MotionClipFrames(it, modifier, onFirstFrame, onEnded, onError) }
}
