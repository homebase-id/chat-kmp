package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.chat.conversationlist.FullScreenOverlay

@Composable
internal actual fun MotionClipPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) = VideoPlayerSurface(
    data = data,
    modifier = modifier,
    muted = true,
    useNativeControls = false,
    // iOS: report the first frame only once the clip is ready, and keep a muted clip's audio decoder off.
    useInlineOptimizations = true,
    useZoomFill = true,
    onFirstFrame = onFirstFrame,
    onEnded = onEnded,
    onError = { onError() },
)
