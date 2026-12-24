package id.homebase.core.ui.screens.location.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.util.formatTime
import id.homebase.resources.MR
import id.homebase.resources.location_history_devices
import id.homebase.resources.location_history_distance
import id.homebase.resources.location_history_empty
import id.homebase.resources.location_history_enable_tracking
import id.homebase.resources.location_history_pause
import id.homebase.resources.location_history_play
import id.homebase.resources.location_history_replay
import id.homebase.resources.location_history_span
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first

// Releasing the scrubber within this fraction of the left edge counts as a
// "rewind to start" and replays the animated sweep.
private const val REWIND_REPLAY_FRACTION = 0.02f
private const val DAY_MS = 24L * 60 * 60 * 1000

/**
 * Reusable animated playback of **one day** of GPS movement: an inset map that
 * auto-plays a time-warped sweep once (slow through movement, fast through idle),
 * dwell dots, a day-stats row, and a 24-hour scrubber (drag to a time to inspect
 * it; release at the far left to replay). Self-contained — owns its own clock and
 * tile provider — so it can show the local History day, or any pulled day from
 * another identity (e.g. a family member during an emergency).
 *
 * Whose day this is lives in the host screen's title (see #894), not here.
 *
 * @param dayStartMs device-local midnight of the shown day (anchors the 24h slider).
 */
@Composable
fun DayPlaybackMap(
    traces: List<DeviceTrace>,
    dayStartMs: Long,
    showMapTiles: Boolean,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    /** Whether personal location history is on. Drives the empty-state "turn on tracking" hint. */
    allowLocationHistory: Boolean = true,
    /** Tap target for the empty-state "turn on location tracking" link. Null ⇒ no link (the link is
     *  only meaningful for one's own history, so non-history callers leave it null). */
    onEnableTracking: (() -> Unit)? = null,
) {
    val previewProvider = koinInject<LocationPreviewProvider>()
    // Playback model + stats derive from the day's points (cheap, O(points)).
    val playback = remember(traces) { DayPlayback.build(traces) }
    val stats = remember(traces) { LocationHistoryAssembler.stats(traces) }
    val isEmpty = !isLoading && traces.isEmpty()
    val motion = MaterialTheme.motionScheme

    // ── Playback / scrubber state (reset per day) ──
    // `clockMs` is the single source of truth: the day-instant the map renders.
    var clockMs by remember(dayStartMs) { mutableLongStateOf(dayStartMs) }
    var isScrubbing by remember(dayStartMs) { mutableStateOf(false) }
    var isPlaying by remember(dayStartMs) { mutableStateOf(false) }
    var autoPlayed by remember(dayStartMs) { mutableStateOf(false) }

    val loading by rememberUpdatedState(isLoading)

    // Auto-play once per day.
    LaunchedEffect(dayStartMs, playback) {
        // While loading, `traces` may still be the previous day's: the new day's arrival relaunches this effect.
        snapshotFlow { loading }.first { !it }
        if (playback == null || autoPlayed || isScrubbing) return@LaunchedEffect
        autoPlayed = true
        clockMs = playback.firstFixMs
        isPlaying = true
    }

    // A warped sweep from wherever the clock stands; from the start once it has reached the end.
    LaunchedEffect(playback, isPlaying) {
        if (playback == null || !isPlaying) return@LaunchedEffect
        val from = playback.progressAtClock(clockMs).let { if (it >= 1f) 0f else it }
        val total = playback.totalAnimMillis.toLong().coerceAtLeast(1L)
        val startNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val progress = (from + ((now - startNanos) / 1_000_000).toFloat() / total).coerceIn(0f, 1f)
            clockMs = playback.clockAtProgress(progress)
            if (progress >= 1f) break
        }
        clockMs = playback.lastFixMs
        isPlaying = false
    }

    Column(modifier = modifier.fillMaxSize()) {
        // ── Trace canvas ──
        // Card clips and insets the map so it doesn't run into whatever sits
        // above it or the stats/scrubber below.
        Card(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                LocationTraceCanvas(
                    traces = traces,
                    showMapTiles = showMapTiles,
                    fetchTile = { z, x, y -> previewProvider.getTilePng(z, x, y) },
                    playbackClockMs = if (playback != null) ({ clockMs }) else null,
                    dwellStops = playback?.stops ?: emptyList(),
                )
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else if (isEmpty) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(MR.string.location_history_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        // Only when this is the user's own history (onEnableTracking provided) and the
                        // day is empty *because* tracking is off — nudge them to turn it on.
                        if (onEnableTracking != null && !allowLocationHistory) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(MR.string.location_history_enable_tracking),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.clickable { onEnableTracking() },
                            )
                        }
                    }
                }
            }
        }

        // ── Stats ──
        AnimatedVisibility(
            visible = stats.pointCount > 0,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(
                        MR.string.location_history_distance,
                        ((stats.distanceMeters / 100.0).roundToInt() / 10.0).toString(),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.alignByBaseline(),
                )
                if (stats.firstFixMs != null && stats.lastFixMs != null) {
                    Text(
                        text = stringResource(
                            MR.string.location_history_span,
                            formatTime(Instant.fromEpochMilliseconds(stats.firstFixMs)),
                            formatTime(Instant.fromEpochMilliseconds(stats.lastFixMs)),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                // One device is the usual day; the count only matters when the traces differ in colour.
                if (stats.deviceCount > 1) {
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = pluralStringResource(MR.plurals.location_history_devices, stats.deviceCount, stats.deviceCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
        }

        // ── 24h scrubber (the only playback control) ──
        AnimatedVisibility(
            visible = playback != null,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            if (playback != null) {
                PlaybackScrubber(
                    clockMs = { clockMs },
                    dayStartMs = dayStartMs,
                    isPlaying = isPlaying,
                    atEnd = { clockMs >= playback.lastFixMs },
                    onPlayPause = { isPlaying = !isPlaying },
                    onScrub = { v ->
                        isScrubbing = true
                        isPlaying = false
                        clockMs = dayStartMs + (v * DAY_MS).toLong()
                    },
                    onScrubFinished = {
                        isScrubbing = false
                        // Released at the far left → rewind and replay the sweep.
                        val frac = (clockMs - dayStartMs).toFloat() / DAY_MS
                        if (frac <= REWIND_REPLAY_FRACTION) isPlaying = true
                    },
                )
            }
        }
    }
}

// Reads the sweep clock in its own scope, so a playback frame recomposes only the scrubber.
@Composable
private fun PlaybackScrubber(
    clockMs: () -> Long,
    dayStartMs: Long,
    isPlaying: Boolean,
    atEnd: () -> Boolean,
    onPlayPause: () -> Unit,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
) {
    val clock = clockMs()
    val fraction = ((clock - dayStartMs).toFloat() / DAY_MS).coerceIn(0f, 1f)
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val labelScale by animateFloatAsState(
        targetValue = if (dragged || pressed) 1.15f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )
    val buttonSize = IconButtonDefaults.mediumContainerSize()
    val colors = SliderDefaults.colors()
    Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)) {
        ThumbLabel(
            fraction = fraction,
            thumbWidth = ThumbWidth,
            modifier = Modifier.padding(start = buttonSize.width + ButtonGap, bottom = 4.dp),
        ) {
            Text(
                text = formatTime(Instant.fromEpochMilliseconds(clock)),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = labelScale
                        scaleY = labelScale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .background(MaterialTheme.colorScheme.inverseSurface, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ButtonGap),
        ) {
            FilledTonalIconButton(
                onClick = onPlayPause,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(buttonSize),
            ) {
                val (icon, description) = when {
                    isPlaying -> Icons.Default.Pause to MR.string.location_history_pause
                    atEnd() -> Icons.Default.Replay to MR.string.location_history_replay
                    else -> Icons.Default.PlayArrow to MR.string.location_history_play
                }
                Icon(icon, contentDescription = stringResource(description))
            }
            val slider = remember { SliderState() }
            slider.value = fraction
            Slider(
                state = slider,
                onValueChange = onScrub,
                onValueChangeFinished = onScrubFinished,
                interactionSource = interaction,
                thumb = {
                    SliderDefaults.Thumb(
                        interactionSource = interaction,
                        thumbSize = DpSize(ThumbWidth, 44.dp),
                    )
                },
                track = {
                    SliderDefaults.Track(
                        sliderState = it,
                        modifier = Modifier
                            .height(24.dp)
                            .drawWithContent {
                                drawContent()
                                // 6:00, 12:00 and 18:00, so the day's shape reads at a glance.
                                for (quarter in 1..3) {
                                    val at = quarter / 4f
                                    drawCircle(
                                        color = if (at < it.value) colors.activeTickColor else colors.inactiveTickColor,
                                        radius = 2.dp.toPx(),
                                        center = Offset(at * size.width, size.height / 2),
                                    )
                                }
                            },
                        drawStopIndicator = null,
                        trackCornerSize = 12.dp,
                    )
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private val ThumbWidth = 4.dp
private val ButtonGap = 8.dp

// Centres the label over the slider's thumb, which travels thumbWidth / 2 in from each edge, and keeps it inside the row.
@Composable
private fun ThumbLabel(fraction: Float, thumbWidth: Dp, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        val label = measurables.single().measure(constraints.copy(minWidth = 0))
        val width = constraints.maxWidth
        val half = thumbWidth.toPx() / 2
        val centre = half + fraction * (width - 2 * half)
        val x = (centre - label.width / 2f).roundToInt().coerceIn(0, (width - label.width).coerceAtLeast(0))
        layout(width, label.height) { label.place(x, 0) }
    }
}

/**
 * Convenience overload taking one subject's flat day-point list (as the emergency
 * feature would pull for a family member) — gap-segments it into a single trace and
 * plays it back. Points keep `steps`/`bat`. Whose day it is lives in the host title.
 */
@Composable
fun DayPlaybackMap(
    points: List<BufferedLocationPoint>,
    subjectId: Uuid,
    dayStartMs: Long,
    showMapTiles: Boolean,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
) {
    val traces = remember(points, subjectId) {
        LocationHistoryAssembler.singleDeviceTraces(points, subjectId)
    }
    DayPlaybackMap(
        traces = traces,
        dayStartMs = dayStartMs,
        showMapTiles = showMapTiles,
        modifier = modifier,
        isLoading = isLoading,
    )
}
