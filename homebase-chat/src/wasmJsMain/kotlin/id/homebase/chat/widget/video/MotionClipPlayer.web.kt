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
    var url by remember(data) { mutableStateOf<String?>(null) }

    LaunchedEffect(data) {
        try {
            val blobUrl = payloadReader.mp4BlobUrl(data)
            if (blobUrl == null) onError() else url = blobUrl
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "MotionClipPlayer: the clip couldn't be fetched" }
            onError()
        }
    }
    DisposableEffect(url) {
        onDispose { url?.let(::revokeObjectUrlJs) }
    }

    url?.let { MotionClipFrames(it, modifier, onFirstFrame, onEnded, onError) }
}
