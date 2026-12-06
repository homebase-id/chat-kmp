package id.homebase.chat.widget.video

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.indication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.cd_pause_video
import id.homebase.resources.cd_play_video
import id.homebase.resources.cd_video_position
import id.homebase.resources.cd_video_skip_back
import id.homebase.resources.cd_video_skip_forward
import id.homebase.resources.upload_percent
import id.homebase.resources.video_error_try_again
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val SignalAndroidEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

@Composable
fun VideoPlaybackControls(
    playback: VideoPlayback,
    style: VideoControlsStyle,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(modifier.fillMaxWidth()) {
            Ltr { ScrubberRow(playback, style, Modifier.fillMaxWidth()) }
            if (leading != null || trailing != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { leading?.invoke() }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { trailing?.invoke() }
                }
            }
        }
    }
}

/** Over the middle of a video: play/pause between the ±15 s buttons, ringed while the video downloads or buffers. */
@Composable
fun VideoCenterTransport(
    playback: VideoPlayback,
    style: VideoControlsStyle,
    downloadProgress: Float?,
    modifier: Modifier = Modifier,
    // Ready but not yet showing its first frame.
    starting: Boolean = false,
) {
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Ltr {
            val skips = showsSkipButtons(playback.durationMs)
            // A tap between the buttons must not reach the video and hide the chrome.
            Row(modifier.pointerInput(Unit) { detectTapGestures { } }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CENTER_SPACING)) {
                if (skips) SkipButton(playback, style, forward = false)
                // The ring runs round the disc's edge, on the scrim, so it shows on any backdrop.
                Box(Modifier.size(CENTER_BUTTON)) {
                    PlayPauseButton(playback, style)
                    when {
                        downloadProgress != null -> DownloadRing(downloadProgress)
                        playback.isBuffering || starting -> BufferingRing()
                    }
                }
                if (skips) SkipButton(playback, style, forward = true)
            }
        }
    }
}

/** Alone over a video whose chrome is hidden, while it downloads ([downloadProgress]) or buffers. */
@Composable
fun VideoLoadingRing(downloadProgress: Float?, modifier: Modifier = Modifier) {
    Box(modifier.size(CENTER_BUTTON).overVideo()) {
        if (downloadProgress != null) DownloadRing(downloadProgress) else BufferingRing()
    }
}

@Composable
private fun BoxScope.DownloadRing(progress: Float) {
    val downloaded = stringResource(MR.string.upload_percent, (progress * 100).toInt())
    CircularProgressIndicator(
        progress = { progress },
        modifier = Modifier.matchParentSize().testTag("videoDownloading").semantics { contentDescription = downloaded },
        color = Color.White,
        trackColor = Color.White.copy(alpha = 0.3f),
    )
}

@Composable
private fun BoxScope.BufferingRing() = CircularProgressIndicator(Modifier.matchParentSize().testTag("videoBuffering"), color = Color.White)

/** The play glyph [VideoCenterTransport] draws, for a video that isn't playing here yet. */
@Composable
fun VideoPlayDisc(modifier: Modifier = Modifier) {
    Box(modifier.size(CENTER_BUTTON).overVideo(), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(CENTER_ICON))
    }
}

// White on a dimmed disc whatever the theme: it sits over a photo or video.
@Composable
private fun Modifier.overVideo(): Modifier = clip(CircleShape).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))

private val CENTER_BUTTON = 64.dp
private val CENTER_ICON = 36.dp
private val CENTER_SPACING = 32.dp
private val CENTER_SKIP = 48.dp

// A timeline runs left to right in every language, as in both Signal apps; Share and Forward follow the locale.
@Composable
private fun Ltr(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
private fun ScrubberRow(playback: VideoPlayback, style: VideoControlsStyle, modifier: Modifier) {
    val textStyle = MaterialTheme.typography.bodyMedium.let { if (style.tabularTimeLabels) it.copy(fontFeatureSettings = "tnum") else it }
    val color = MaterialTheme.colorScheme.onSurface
    Row(
        modifier.padding(horizontal = style.timeInset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (style.scrubberThumbRadius == null) 12.dp else 4.dp),
    ) {
        // Derived, so the labels recompose once a second rather than on every publish.
        val elapsed by remember(playback, style) { derivedStateOf { formatPlaybackTime(playback.positionMs, style) } }
        val remaining by remember(playback, style) {
            derivedStateOf { formatRemainingTime(playback.positionMs, playback.durationMs, style) }
        }
        Text(elapsed, style = textStyle, color = color, modifier = Modifier.testTag("videoElapsed"))
        Scrubber(playback, style, Modifier.weight(1f))
        Text(remaining, style = textStyle, color = color, modifier = Modifier.testTag("videoRemaining"))
    }
}

@Composable
private fun Scrubber(playback: VideoPlayback, style: VideoControlsStyle, modifier: Modifier) {
    val session = remember(playback) { ScrubSession(playback) }
    var dragging by remember { mutableStateOf(false) }
    val played = MaterialTheme.colorScheme.onSurface
    val unplayed = MaterialTheme.colorScheme.onSurface.copy(alpha = if (style.scrubberThumbRadius == null) 0.18f else 0.2f)
    val description = stringResource(MR.string.cd_video_position)
    val duration = playback.durationMs
    // Read here, not in the draw block, so the screen reader's value follows playback.
    val positionSeconds by remember(playback) { derivedStateOf { playback.positionMs / 1000 } }
    Canvas(
        modifier
            .height(style.scrubberRowHeight)
            .testTag("videoScrubber")
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(positionSeconds * 1000f,0f..duration.toFloat().coerceAtLeast(1f))
                setProgress { target ->
                    playback.seekTo(target.toLong())
                    true
                }
            }
            .pointerInput(playback) {
                fun at(x: Float) = ((x / size.width).coerceIn(0f, 1f) * playback.durationMs).toLong()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (playback.durationMs <= 0) return@awaitEachGesture
                    down.consume()
                    dragging = true
                    session.start(at(down.position.x))
                    var lastX = down.position.x
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            change.consume()
                            lastX = change.position.x
                            if (!change.pressed) break
                            session.move(at(lastX))
                        }
                    } finally {
                        dragging = false
                        session.stop(at(lastX))
                    }
                }
            },
    ) {
        val fraction = if (duration > 0) playback.positionMs.toFloat() / duration else 0f
        val track = style.scrubberTrackHeight.toPx()
        val y = (size.height - track) / 2f
        val radius = CornerRadius(track / 2f)
        drawRoundRect(unplayed, topLeft = Offset(0f, y), size = Size(size.width, track), cornerRadius = radius)
        drawRoundRect(played, topLeft = Offset(0f, y), size = Size(size.width * fraction, track), cornerRadius = radius)
        val thumb = (if (dragging) style.scrubberThumbDraggedRadius else style.scrubberThumbRadius)?.toPx()
        if (thumb != null) drawCircle(played, radius = thumb, center = Offset(size.width * fraction, size.height / 2f))
    }
}

@Composable
private fun PlayPauseButton(playback: VideoPlayback, style: VideoControlsStyle) {
    val playing = playback.isPlaying
    val description = stringResource(if (playing) MR.string.cd_pause_video else MR.string.cd_play_video)
    IconButton(
        onClick = { if (playing) playback.pause() else playback.play() },
        modifier = Modifier.size(CENTER_BUTTON).overVideo().testTag("videoPlayPause").semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            SwappingIcon(shown = !playing, hiddenRotation = 90f, style = style) { Icon(Icons.Default.PlayArrow, null, Modifier.size(CENTER_ICON)) }
            SwappingIcon(shown = playing, hiddenRotation = -90f, style = style) { Icon(Icons.Default.Pause, null, Modifier.size(CENTER_ICON)) }
        }
    }
}

@Composable
private fun SwappingIcon(shown: Boolean, hiddenRotation: Float, style: VideoControlsStyle, icon: @Composable () -> Unit) {
    val spec = when (style.playPauseSwap) {
        VideoControlsStyle.PlayPauseSwap.Rotate -> tween<Float>(150, easing = SignalAndroidEasing)
        VideoControlsStyle.PlayPauseSwap.Crossfade -> spring(dampingRatio = 0.7f, stiffness = 438f)
    }
    val t by animateFloatAsState(if (shown) 1f else 0f, spec, label = "playPause")
    val rotates = style.playPauseSwap == VideoControlsStyle.PlayPauseSwap.Rotate
    Box(
        Modifier.graphicsLayer {
            alpha = t.coerceIn(0f, 1f)
            if (rotates) {
                rotationZ = (1f - t) * hiddenRotation
                val scale = 0.5f + 0.5f * t
                scaleX = scale
                scaleY = scale
            }
        },
    ) { icon() }
}

private const val HOLD_TO_SCAN_MS = 150L
private const val SCAN_RATE = 2f

@Composable
private fun SkipButton(playback: VideoPlayback, style: VideoControlsStyle, forward: Boolean) {
    val seconds = (SKIP_INTERVAL_MS / 1000).toInt()
    val description = stringResource(if (forward) MR.string.cd_video_skip_forward else MR.string.cd_video_skip_back, seconds)
    val delta = if (forward) SKIP_INTERVAL_MS else -SKIP_INTERVAL_MS
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    val turn by animateFloatAsState(
        if (scanning) (if (forward) 90f else -90f) else 0f,
        spring(dampingRatio = 0.7f, stiffness = 438f),
        label = "scanTurn",
    )
    Box(
        Modifier
            .size(CENTER_SKIP)
            .overVideo()
            .indication(interaction, ripple())
            .testTag(if (forward) "videoSkipForward" else "videoSkipBack")
            .semantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    playback.skipBy(delta)
                    true
                }
            }
            .focusable(interactionSource = interaction)
            .onKeyEvent { e ->
                (e.type == KeyEventType.KeyUp && (e.key == Key.Enter || e.key == Key.Spacebar))
                    .also { if (it) playback.skipBy(delta) }
            }
            .pointerInput(playback, style) {
                detectTapGestures(onPress = { offset ->
                    val press = PressInteraction.Press(offset)
                    interaction.emit(press)
                    var wasPlaying = false
                    var hold: Job? = null
                    if (style.holdToScan) {
                        hold = scope.launch {
                            delay(HOLD_TO_SCAN_MS)
                            wasPlaying = playback.isPlaying
                            // Where the player can't scan, the hold falls back to a skip on release.
                            scanning = playback.setRate(if (forward) SCAN_RATE else -SCAN_RATE)
                        }
                    }
                    val released = tryAwaitRelease()
                    hold?.cancel()
                    interaction.emit(PressInteraction.Release(press))
                    when {
                        scanning -> {
                            scanning = false
                            playback.setRate(if (wasPlaying) 1f else 0f)
                        }
                        released -> playback.skipBy(delta)
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.Replay,
            contentDescription = null,
            modifier = Modifier.size(CENTER_SKIP * 0.66f).graphicsLayer {
                rotationZ = turn
                if (forward) scaleX = -1f
            },
        )
        Text(
            seconds.toString(),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** What every video surface draws when playback fails; [onRetry] is offered only for a failure that can be retried. */
@Composable
fun VideoErrorMessage(failure: VideoFailure, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    // Its own container, so it reads over black video, a thumbnail or the viewer's surface alike.
    Surface(
        modifier.padding(24.dp).testTag("videoError"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Default.ErrorOutline, contentDescription = null, modifier = Modifier.size(48.dp))
            Text(failure.message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            if (failure.retryable && onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.testTag("videoRetry")) { Text(stringResource(MR.string.video_error_try_again)) }
            }
        }
    }
}
