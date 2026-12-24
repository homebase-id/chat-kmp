package id.homebase.core.ui.screens.location.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.ui.screens.location.MapEmptyMessage
import id.homebase.core.util.formatTime
import id.homebase.resources.MR
import id.homebase.resources.location_history_devices
import id.homebase.resources.location_history_distance
import id.homebase.resources.location_history_empty
import id.homebase.resources.location_history_enable_tracking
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
    /** Where to centre the map on a day with no points: the subject's last known position. */
    emptyCenter: BufferedLocationPoint? = null,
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
    var autoPlayed by remember(dayStartMs) { mutableStateOf(false) }
    // Bumped to replay the sweep (rewind-to-start gesture); part of the effect key.
    var replayToken by remember(dayStartMs) { mutableIntStateOf(0) }

    val loading by rememberUpdatedState(isLoading)

    // Auto-play once per day (and again on each replay): a warped sweep.
    LaunchedEffect(dayStartMs, playback, replayToken) {
        // While loading, `traces` may still be the previous day's: the new day's arrival relaunches this effect.
        snapshotFlow { loading }.first { !it }
        if (playback == null || autoPlayed || isScrubbing) return@LaunchedEffect
        autoPlayed = true
        clockMs = playback.firstFixMs
        val total = playback.totalAnimMillis.toLong().coerceAtLeast(1L)
        val startNanos = withFrameNanos { it }
        while (!isScrubbing) {
            val now = withFrameNanos { it }
            val progress = (((now - startNanos) / 1_000_000).toFloat() / total).coerceIn(0f, 1f)
            clockMs = playback.clockAtProgress(progress)
            if (progress >= 1f) break
        }
        if (!isScrubbing) clockMs = playback.lastFixMs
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
                    emptyCenter = emptyCenter,
                )
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else if (isEmpty) {
                    val message = @Composable {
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
                    if (showMapTiles && emptyCenter != null) {
                        MapEmptyMessage(modifier = Modifier.align(Alignment.BottomCenter), content = message)
                    } else {
                        Column(
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) { message() }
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
                Column {
                    PlaybackScrubber(
                        clockMs = { clockMs },
                        dayStartMs = dayStartMs,
                        onScrub = { v ->
                            isScrubbing = true
                            clockMs = dayStartMs + (v * DAY_MS).toLong()
                        },
                        onScrubFinished = {
                            isScrubbing = false
                            // Released at the far left → rewind and replay the sweep.
                            val frac = (clockMs - dayStartMs).toFloat() / DAY_MS
                            if (frac <= REWIND_REPLAY_FRACTION) {
                                autoPlayed = false
                                replayToken++
                            }
                        },
                    )
                }
            }
        }
    }
}

// Reads the sweep clock in its own scope, so a playback frame recomposes only the scrubber.
@Composable
private fun PlaybackScrubber(
    clockMs: () -> Long,
    dayStartMs: Long,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
) {
    val clock = clockMs()
    Text(
        text = formatTime(Instant.fromEpochMilliseconds(clock)),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        textAlign = TextAlign.Center,
    )
    val slider = remember { SliderState() }
    slider.value = ((clock - dayStartMs).toFloat() / DAY_MS).coerceIn(0f, 1f)
    Slider(
        state = slider,
        onValueChange = onScrub,
        onValueChangeFinished = onScrubFinished,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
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
