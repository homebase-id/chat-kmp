package id.homebase.core.ui.screens.location.history

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import id.homebase.api.client.location.WebMercator
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.location.map.TiledMapView
import id.homebase.core.ui.screens.location.emptyMapBbox
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.ui.theme.MapTileBackdrop
import id.homebase.core.location.map.mapTilesDark
import kotlin.math.max
import kotlin.math.min

/**
 * History/Find-Device map: GPS traces (and optional playback + dwell dots) drawn over an OSM basemap.
 * A thin wrapper over the shared [TiledMapView] — this composable owns only the History-specific
 * overlay (trace polylines, playhead, dwell dots); all viewport/zoom/tile behaviour lives in
 * [TiledMapView]/[id.homebase.core.location.map].
 */
@Composable
fun LocationTraceCanvas(
    traces: List<DeviceTrace>,
    showMapTiles: Boolean,
    fetchTile: suspend (zoom: Int, x: Int, y: Int) -> ByteArray?,
    modifier: Modifier = Modifier,
    /** False for preview cards: no pan/zoom gestures (the card itself is clickable). */
    interactive: Boolean = true,
    /** Emphasize each trace's final position (Find device): bigger dot + halo. */
    highlightLast: Boolean = false,
    /**
     * Playback: when set, each trace is drawn only up to this instant (with an
     * interpolated leading edge + a playhead marker on the active segment). Null =
     * the static full-day view.
     */
    playbackClockMs: (() -> Long)? = null,
    /** Places the user lingered; drawn as dots sized by dwell length (see [dwellRadiusDp]). */
    dwellStops: List<DwellStop> = emptyList(),
    /** Where to centre the map when [traces] is empty; null leaves an empty map blank. */
    emptyCenter: BufferedLocationPoint? = null,
) {
    // Project once per data change: trace -> segments -> unit-space points.
    val unitTraces = remember(traces) {
        traces.map { trace ->
            trace.segments.map { segment ->
                segment.map { p -> WebMercator.latLonToUnit(p.lat, p.lon) }
            }
        }
    }
    val unitStops = remember(dwellStops) {
        dwellStops.map { WebMercator.latLonToUnit(it.lat, it.lon) }
    }
    val bbox = remember(unitTraces, emptyCenter) {
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        unitTraces.forEach { segs ->
            segs.forEach { seg ->
                seg.forEach { (x, y) ->
                    minX = min(minX, x); maxX = max(maxX, x)
                    minY = min(minY, y); maxY = max(maxY, y)
                }
            }
        }
        if (minX <= maxX) {
            doubleArrayOf(minX, minY, maxX, maxY)
        } else emptyCenter?.let(::emptyMapBbox)
    }
    val tilesDark = mapTilesDark()
    val traceColors = HomebaseTheme.extendedColors.mapTraces
    val halo = if (showMapTiles && !tilesDark) Color.White else MaterialTheme.colorScheme.surfaceContainerHighest
    val backdrop = if (tilesDark) MaterialTheme.colorScheme.surfaceContainerHighest else MapTileBackdrop

    TiledMapView(
        bbox = bbox,
        showMapTiles = showMapTiles,
        fetchTile = fetchTile,
        modifier = if (showMapTiles && bbox != null) modifier.background(backdrop) else modifier,
        interactive = interactive,
        resetViewportOn = traces,
        onDrawOverlay = { project ->
            drawTraceOverlay(
                project = project,
                traces = traces,
                unitTraces = unitTraces,
                unitStops = unitStops,
                dwellStops = dwellStops,
                traceColors = traceColors,
                halo = halo,
                showMapTiles = showMapTiles,
                highlightLast = highlightLast,
                playbackClockMs = playbackClockMs?.invoke(),
            )
        },
    )
}

/** Markers are drawn last so a dwell stop never buries them. */
private fun DrawScope.drawTraceOverlay(
    project: (Double, Double) -> Offset,
    traces: List<DeviceTrace>,
    unitTraces: List<List<List<Pair<Double, Double>>>>,
    unitStops: List<Pair<Double, Double>>,
    dwellStops: List<DwellStop>,
    traceColors: List<Color>,
    halo: Color,
    showMapTiles: Boolean,
    highlightLast: Boolean,
    playbackClockMs: Long?,
) {
    fun toPx(unit: Pair<Double, Double>): Offset = project(unit.first, unit.second)

    val strokeWidth = 4.dp.toPx()
    val clock = playbackClockMs
    val starts = mutableListOf<Pair<Offset, Color>>()
    val pins = mutableListOf<Pair<Offset, Color>>()

    unitTraces.forEachIndexed { traceIndex, segments ->
        val color = traceColors[traceIndex % traceColors.size]
        val tsegs = traces[traceIndex].segments
        var tracePlayhead: Pair<Double, Double>? = null
        segments.forEachIndexed { segIndex, unitSeg ->
            if (unitSeg.isEmpty()) return@forEachIndexed
            val times = tsegs[segIndex]
            // Clip the segment to `clock`: keep points already reached, then
            // interpolate one leading edge to the exact instant (= the playhead).
            val drawPts: List<Pair<Double, Double>> = if (clock == null) {
                unitSeg
            } else {
                if (clock < times.first().t) return@forEachIndexed // not started yet
                val cutoff = times.count { it.t <= clock }
                if (cutoff >= unitSeg.size) {
                    unitSeg
                } else {
                    val p0 = unitSeg[cutoff - 1]
                    val p1 = unitSeg[cutoff]
                    val t0 = times[cutoff - 1].t
                    val t1 = times[cutoff].t
                    val f = if (t1 > t0) (clock - t0).toDouble() / (t1 - t0) else 0.0
                    val head = p0.first + (p1.first - p0.first) * f to
                        p0.second + (p1.second - p0.second) * f
                    tracePlayhead = head
                    unitSeg.subList(0, cutoff) + head
                }
            }
            if (drawPts.size == 1) {
                drawCircle(color, radius = strokeWidth, center = toPx(drawPts.first()))
                return@forEachIndexed
            }
            val path = Path()
            val first = toPx(drawPts.first())
            path.moveTo(first.x, first.y)
            for (i in 1 until drawPts.size) {
                val p = toPx(drawPts[i])
                path.lineTo(p.x, p.y)
            }
            if (showMapTiles) {
                // Cartography casing keeps the route readable over any tile content.
                drawPath(
                    path = path,
                    color = halo.copy(alpha = 0.9f),
                    style = Stroke(width = strokeWidth + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        val started = clock == null || (tsegs.firstOrNull()?.firstOrNull()?.let { clock >= it.t } ?: false)
        if (started) segments.firstOrNull()?.firstOrNull()?.let { starts.add(toPx(it) to color) }
        // The playhead and the end pin are one marker, so nothing pops when playback lands.
        val lastT = tsegs.lastOrNull()?.lastOrNull()?.t
        val finished = clock == null || (lastT != null && clock >= lastT)
        val pin = tracePlayhead ?: if (finished) segments.lastOrNull()?.lastOrNull() else null
        pin?.let { pins.add(toPx(it) to color) }
    }

    val haloRing = Stroke(width = 1.5.dp.toPx())
    val stopRing = Stroke(width = 2.dp.toPx())
    unitStops.forEachIndexed { i, unit ->
        val stop = dwellStops[i]
        val effDur = if (clock == null) {
            stop.durationMs
        } else {
            if (clock < stop.startMs) return@forEachIndexed // not reached yet
            minOf(clock, stop.endMs) - stop.startMs
        }
        val r = dwellRadiusDp(effDur).dp.toPx()
        val c = traceColors[stop.deviceIndex % traceColors.size]
        val center = toPx(unit)
        drawCircle(halo, r + 1.75.dp.toPx(), center, style = haloRing)
        drawCircle(c.copy(alpha = 0.16f), r, center)
        drawCircle(c, r, center, style = stopRing)
    }

    starts.forEach { (center, color) ->
        drawCircle(halo, 7.dp.toPx(), center)
        drawCircle(color, 5.dp.toPx(), center, style = Stroke(width = 3.dp.toPx()))
    }
    pins.forEach { (center, color) ->
        if (highlightLast) {
            drawCircle(color.copy(alpha = 0.16f), 20.dp.toPx(), center)
            drawCircle(color.copy(alpha = 0.4f), 20.dp.toPx(), center, style = Stroke(width = 1.dp.toPx()))
        }
        drawCircle(halo, 9.dp.toPx(), center)
        drawCircle(color, 6.5.dp.toPx(), center)
    }
}
