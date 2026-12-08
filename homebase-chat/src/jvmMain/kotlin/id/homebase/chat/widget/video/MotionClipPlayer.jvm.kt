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
) = MotionClipOnVideoSurface(data, modifier, onFirstFrame, onEnded, onError)
