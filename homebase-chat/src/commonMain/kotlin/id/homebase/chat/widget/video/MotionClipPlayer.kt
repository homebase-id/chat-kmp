package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.chat.conversationlist.FullScreenOverlay

/**
 * Plays a Live or motion photo's clip in [modifier]'s box, under its still. Every platform where
 * [playsMotionClips] is true:
 * - plays it once from the start, muted, with no controls, cropped to fill the box;
 * - takes no touches and draws under whatever the caller draws over it, so a touch reaches the still;
 * - calls [onFirstFrame] once, when the first decoded frame is ready to show (iOS: when the player is
 *   ready, a moment earlier), [onEnded] when the clip ends, and [onError] when it can't be fetched,
 *   decoded or started, a refused autoplay included; either one means the clip is done;
 * - stops and frees the player when it leaves the composition.
 */
@Composable
internal expect fun MotionClipPlayer(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
)
