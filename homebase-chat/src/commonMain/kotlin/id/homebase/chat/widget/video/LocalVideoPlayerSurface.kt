package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Plays the local video at [filePath] inline with the platform's controls, looping until it leaves composition.
 * Nothing of the video shows until its first frame is painted at the video's own shape, never stretched to the view;
 * [onFirstFrameRendered] fires then, once, on the main thread. An unreadable file draws nothing.
 * A non-null [playback] replaces the platform's controls with the caller's; see [VideoPlayback].
 * [onError] is called, on the main thread, when the file can't be played, and the caller then shows the failure:
 * every platform reports a file it can't open (desktop: no player installed); Android also one failing during playback.
 * Without [onError], desktop says itself that VLC is needed.
 */
@Composable
expect fun LocalVideoPlayerSurface(
    filePath: String,
    modifier: Modifier = Modifier,
    onFirstFrameRendered: (() -> Unit)? = null,
    playback: VideoPlayback? = null,
    onError: ((VideoFailure) -> Unit)? = null,
)

/**
 * A video surface specialised for the trim screen: clips playback to
 * `[clipStartMs, clipEndMs]`, loops within that range, exposes the current playhead via
 * [onPositionMs] (~30 Hz), and accepts external seek requests via [seekRequestMs] (the
 * player seeks whenever this value changes; pass a fresh value or null).
 *
 * No on-screen playback controls — the trim screen draws its own.
 *
 * [onFirstFrameRendered] fires once per [filePath] when the first frame is on screen. A missing or
 * unreadable [filePath] renders nothing and never throws. [hideWhenPaused] hides the video while
 * [isPlaying] is false; only web honours it today, the other targets ignore it. [onError] as for
 * [LocalVideoPlayerSurface].
 */
@Composable
expect fun TrimmableVideoPlayerSurface(
    filePath: String,
    clipStartMs: Long,
    clipEndMs: Long,
    isPlaying: Boolean,
    seekRequestMs: Long?,
    onPositionMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onFirstFrameRendered: (() -> Unit)? = null,
    hideWhenPaused: Boolean = false,
    onError: ((VideoFailure) -> Unit)? = null,
)
