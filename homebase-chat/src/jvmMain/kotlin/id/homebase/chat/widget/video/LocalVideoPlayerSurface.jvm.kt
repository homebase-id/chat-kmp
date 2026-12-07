package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun LocalVideoPlayerSurface(
    filePath: String,
    modifier: Modifier,
    onFirstFrameRendered: (() -> Unit)?,
    playback: VideoPlayback?,
    onError: ((VideoFailure) -> Unit)?,
) {
    DesktopVideoPlayer(
        videoPath = filePath,
        modifier = modifier,
        onFirstFrameRendered = onFirstFrameRendered ?: {},
        playback = playback,
        onVlcMissing = vlcMissingReport(onError),
        onFailed = rememberUnplayableReport(onError),
    )
}

@Composable
private fun vlcMissingReport(onError: ((VideoFailure) -> Unit)?): (() -> Unit)? {
    val vlcRequired = rememberVlcRequired()
    return onError?.let { report -> { report(vlcRequired) } }
}

@Composable
actual fun TrimmableVideoPlayerSurface(
    filePath: String,
    clipStartMs: Long,
    clipEndMs: Long,
    isPlaying: Boolean,
    seekRequestMs: Long?,
    onPositionMs: (Long) -> Unit,
    modifier: Modifier,
    onFirstFrameRendered: (() -> Unit)?,
    hideWhenPaused: Boolean,
    onError: ((VideoFailure) -> Unit)?,
) {
    DesktopVideoPlayer(
        videoPath = filePath,
        modifier = modifier,
        onFirstFrameRendered = onFirstFrameRendered ?: {},
        showControls = false,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        externalIsPlaying = isPlaying,
        seekRequestMs = seekRequestMs,
        onPositionMs = onPositionMs,
        onVlcMissing = vlcMissingReport(onError),
        onFailed = rememberUnplayableReport(onError),
    )
}
