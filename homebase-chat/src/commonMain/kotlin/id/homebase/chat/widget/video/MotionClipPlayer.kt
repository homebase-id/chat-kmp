package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.chat.conversationlist.FullScreenOverlay

/** A Live or motion photo's clip: plays once, muted, without controls, cropped to fill the box; drawn in the page so a caller's alpha, z-order and touches reach it. */
@Composable
internal expect fun MotionClipPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
)

@Composable
internal fun MotionClipOnVideoSurface(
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
