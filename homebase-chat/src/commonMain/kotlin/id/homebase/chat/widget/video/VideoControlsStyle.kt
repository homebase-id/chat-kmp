package id.homebase.chat.widget.video

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How [VideoPlaybackControls] looks and behaves on a platform, copied from Signal's own viewer there:
 * Signal Android's `MediaPreviewPlayerControlView` and Signal iOS's `VideoPlaybackControls.swift`.
 * Desktop takes the Android style.
 */
@Immutable
data class VideoControlsStyle(
    val padMinutes: Boolean,
    val remainingPrefix: String,
    val tabularTimeLabels: Boolean,
    val timeInset: Dp,
    val scrubberTrackHeight: Dp,
    /** Null for iOS's thumbless track. */
    val scrubberThumbRadius: Dp?,
    val scrubberThumbDraggedRadius: Dp?,
    val scrubberRowHeight: Dp,
    val playPauseSwap: PlayPauseSwap,
    /** Null keeps the chrome until tapped. */
    val autoHideAfterPlayMs: Long?,
    /** Holding a skip button scans at ±2× instead of skipping. */
    val holdToScan: Boolean,
    val dragToDismiss: Boolean,
    val transportBesideScrubberWhenShort: Boolean,
    val skipButtonSize: Dp,
    val transportSpacing: Dp,
) {
    enum class PlayPauseSwap { Rotate, Crossfade }

    companion object {
        val Android = VideoControlsStyle(
            padMinutes = true,
            remainingPrefix = "–",
            tabularTimeLabels = false,
            timeInset = 20.dp,
            scrubberTrackHeight = 4.dp,
            scrubberThumbRadius = 6.dp,
            scrubberThumbDraggedRadius = 8.dp,
            scrubberRowHeight = 55.dp,
            playPauseSwap = PlayPauseSwap.Rotate,
            autoHideAfterPlayMs = 2_000,
            holdToScan = false,
            dragToDismiss = false,
            transportBesideScrubberWhenShort = false,
            skipButtonSize = 36.dp,
            transportSpacing = 16.dp,
        )

        val Ios = VideoControlsStyle(
            padMinutes = false,
            remainingPrefix = "-",
            tabularTimeLabels = true,
            timeInset = 16.dp,
            scrubberTrackHeight = 10.dp,
            scrubberThumbRadius = null,
            scrubberThumbDraggedRadius = null,
            scrubberRowHeight = 36.dp,
            playPauseSwap = PlayPauseSwap.Crossfade,
            autoHideAfterPlayMs = null,
            holdToScan = true,
            dragToDismiss = true,
            transportBesideScrubberWhenShort = true,
            skipButtonSize = 48.dp,
            transportSpacing = 12.dp,
        )
    }
}

/** The style for this platform, or null on web, where the browser's `<video>` draws its own controls. */
expect val platformVideoControlsStyle: VideoControlsStyle?

/** Signal's clock: minutes and seconds, minutes running past 59 rather than adding hours. */
fun formatPlaybackTime(ms: Long, style: VideoControlsStyle): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000
    val minutes = (totalSeconds / 60).toString()
    val seconds = (totalSeconds % 60).toString().padStart(2, '0')
    return "${if (style.padMinutes) minutes.padStart(2, '0') else minutes}:$seconds"
}

/** The true time left. Signal iOS's label subtracts nothing (it formats the asset's whole duration); this doesn't copy that. */
fun formatRemainingTime(positionMs: Long, durationMs: Long, style: VideoControlsStyle): String =
    style.remainingPrefix + formatPlaybackTime((durationMs - positionMs).coerceAtLeast(0L), style)
