package id.homebase.chat.widget.video

import id.homebase.api.video.VideoPlayerData
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.resources.MR
import id.homebase.resources.video_error_generic
import id.homebase.resources.video_error_unreachable
import org.jetbrains.compose.resources.stringResource

/**
 * Plays [data] on a surface filling [modifier], with the platform's own player (ExoPlayer, AVPlayer, VLC, `<video>`).
 * [onProgress] reports 0..1; [muted] silences it; a source that cannot be played calls [onError] with a message and draws nothing.
 * With [playback] the host draws the loading state, and the surface draws no spinner of its own.
 * Released when it leaves composition. All callbacks run on the main thread.
 */
@Composable
expect fun VideoPlayerSurface(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier = Modifier,
    onProgress: (Float) -> Unit = {},
    muted: Boolean = false,
    /**
     * Whether the platform's built-in playback controls (tap-to-show
     * play/pause/scrubber) should be active. The moments-feed carousel sets
     * this to `false` so the native view doesn't swallow horizontal drag
     * events the HorizontalPager needs for paging. Defaults to `true` to
     * preserve existing full-screen/single-video behaviour.
     */
    useNativeControls: Boolean = true,
    /**
     * Opt into the inline-tile playback optimizations: warm player pool,
     * audio-renderer-off-when-muted, and first-frame-paint gating. Off by
     * default so existing callers (chat full-screen, moments-detail
     * full-screen) keep their current behaviour exactly. Set to `true` from
     * the moments inline tile to dark-launch the optimizations there first.
     *
     * Each actual decides which subset of these tricks applies on its
     * platform — Android already pools its ExoPlayers unconditionally so the
     * flag is a no-op there; the iOS actual is the primary consumer.
     */
    useInlineOptimizations: Boolean = false,
    /**
     * Initial playback position the underlying player should seek to after
     * `prepare()`. Used for the feed→detail (and detail→feed) handoff so the
     * second screen picks up where the first left off. Pass `0L` (the
     * default) for "start at the beginning."
     */
    startPositionMs: Long = 0L,
    /**
     * Invoked periodically with the current playback position while the
     * video is playing. Callers are expected to throttle their own writes
     * downstream — the actual fires no more frequently than ~once per
     * 500 ms. Used by the inline tile to push the latest position into
     * [id.homebase.core.moments.services.MomentsVideoSession] so the
     * handoff is fresh whenever the user navigates away.
     */
    onPositionUpdate: (Long) -> Unit = {},
    /**
     * Fires once per mount, when the underlying player has pushed its first
     * decoded frame to the rendering surface at the video's own size (Android
     * fits the view a layout after the frame renders, and hides it until then). Callers use this to drop a
     * thumbnail overlay drawn over the player — the moments inline tile keeps
     * the thumbnail visible until this fires so the user never sees the
     * empty/garbage texture state during decoder warm-up.
     *
     * Best-effort on platforms without an exact first-frame callback (iOS,
     * web): may fire on "ready to play" instead, which is a few frames early.
     */
    onFirstFrame: () -> Unit = {},
    /**
     * Override the video's resize behaviour when the caller is using native
     * controls. `false` (default) → fit-with-letterbox (Android
     * `RESIZE_MODE_FIT` / iOS `.resizeAspect`): whole frame visible, black
     * bars fill the aspect-ratio mismatch. `true` → crop-to-fill (Android
     * `RESIZE_MODE_ZOOM` / iOS `.resizeAspectFill`): the video fills the
     * surface edge-to-edge; portions that don't match the surface aspect are
     * cropped off the edges.
     *
     * Ignored when [useNativeControls] is false — that branch is the feed
     * carousel, which always crops to its own locked aspect.
     */
    useZoomFill: Boolean = false,
    /**
     * Fires once when the underlying player reaches the end of the clip
     * (Android `STATE_ENDED`, iOS `AVPlayerItemDidPlayToEndTime`, Desktop VLC
     * `finished()`, web `<video> ended`). The moments inline tile uses this to
     * pause-at-last-frame and raise a "Watch again" affordance instead of
     * looping. Best-effort on platforms without an exact callback. No-op by
     * default so existing full-screen callers keep their current behaviour.
     */
    onEnded: () -> Unit = {},
    /**
     * Replay trigger. Each time the caller increments this past its previous
     * value the actual seeks the live player back to 0 and resumes — *in
     * place*, without remounting the surface (so no thumbnail flash, no
     * re-download, and the feed↔detail position handoff isn't disturbed). `0`
     * (the default) means "never replayed yet" and is ignored. Used by the
     * "Watch again" button after [onEnded] has fired.
     */
    replayToken: Int = 0,
    /**
     * Pause the player *in place* without tearing the surface down — the
     * current frame stays on screen and playback resumes from the same
     * position when this flips back to `false`. Used by the moments inline
     * tile's press-and-hold-to-pause gesture (Instagram-style). Defaults to
     * `false` so existing callers, which pause by unmounting the surface, are
     * unaffected.
     */
    paused: Boolean = false,
    /**
     * Fires when playback fails, with what to tell the user and whether trying again can help; see [VideoFailure]
     * for what all four platforms report. The surface also draws the failure centred in its own bounds, but a
     * caller that draws a thumbnail *over* the surface (the moments inline tile keeps its poster up until
     * [onFirstFrame], which a failed playback never reaches) hides it and has to raise it above that itself.
     *
     * May fire more than once for a single mount if the player reports successive errors; the latest wins.
     */
    onError: (VideoFailure) -> Unit = {},
    /**
     * Non-null: a failure the surface draws that is [VideoFailure.retryable] offers "Try again", which calls this.
     * The surface doesn't retry by itself: the caller mounts it afresh.
     */
    onRetry: (() -> Unit)? = null,
    /** Non-null: the caller draws the controls; see [VideoPlayback] for what the surface owes it. Overrides [useNativeControls]. */
    playback: VideoPlayback? = null,
)

/** Whether a Live or motion photo's clip plays under the photo: web's `<video>` sits above the page and desktop's player always shows its play bar. */
expect val playsMotionClips: Boolean

fun FullScreenOverlay.VideoPlayerData.toVideoData() = VideoPlayerData(
    fileId = fileId,
    driveId = driveId,
    payloadKey = payloadKey,
    keyHeader = keyHeader,
    descriptorContent = payload.descriptorContent,
    peer = peer,
    scratchSub = scratchSub,
    contentType = payload.contentType,
)

/**
 * A playback failure, as the surfaces of all four platforms report it. [retryable] is true only when trying again can
 * help: the video couldn't be fetched (no connection, a timeout, a transfer cut off). A video this device can't
 * play, or one that isn't there, is not.
 */
data class VideoFailure(val message: String, val retryable: Boolean = false)

/** The two messages a failed fetch or setup ends in, read in composition so a failure can be named outside it. */
class VideoFailures internal constructor(private val unreachable: String, private val unplayable: String) {
    /** The failure [cause] is: a lost connection anywhere in its chain can be retried, anything else can't. */
    fun of(cause: Throwable?): VideoFailure =
        if (cause?.isTransientNetworkFailure() == true) VideoFailure(unreachable, retryable = true) else VideoFailure(unplayable)
}

@Composable
fun rememberVideoFailures(): VideoFailures {
    val unreachable = stringResource(MR.string.video_error_unreachable)
    val unplayable = stringResource(MR.string.video_error_generic)
    return remember(unreachable, unplayable) { VideoFailures(unreachable, unplayable) }
}
