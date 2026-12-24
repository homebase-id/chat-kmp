package id.homebase.core.ui.screens.location.livelocation

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.geometry.Offset
import id.homebase.api.client.location.WebMercator
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.location.map.MapCameraState
import id.homebase.core.location.map.TiledMapView
import id.homebase.core.ui.screens.location.emptyMapBbox
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The live-location map: a zoomable OSM basemap ([TiledMapView]) with one avatar dot per [LiveMarker].
 * Markers are composables positioned with `Modifier.offset` reading the live viewport projection, so a
 * pan/zoom frame re-runs only placement math — no recomposition, no avatar reload. `key(marker.key)`
 * keeps each avatar instance stable as positions update.
 */
@Composable
fun LiveLocationMap(
    markers: List<LiveMarker>,
    showMapTiles: Boolean,
    fetchTile: suspend (zoom: Int, x: Int, y: Int) -> ByteArray?,
    modifier: Modifier = Modifier,
    emptyCenter: BufferedLocationPoint? = null,
    cameraState: MapCameraState? = null,
    recenterKey: Int = 0,
    onMarkerClick: (LiveMarker) -> Unit = {},
) {
    // Precompute unit-space coords once per emission (cheap; N is small).
    val unitByKey = remember(markers) {
        markers.associate { it.key to WebMercator.latLonToUnit(it.lat, it.lon) }
    }
    val bbox = remember(unitByKey, emptyCenter) {
        if (unitByKey.isEmpty()) {
            emptyCenter?.let(::emptyMapBbox)
        } else {
            var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
            var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            unitByKey.values.forEach { (x, y) ->
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            // Extra room at the bottom keeps the lowest dot clear of the info card.
            doubleArrayOf(minX, minY, maxX, maxY + (maxY - minY) * 0.4)
        }
    }

    TiledMapView(
        bbox = bbox,
        showMapTiles = showMapTiles,
        fetchTile = fetchTile,
        modifier = modifier,
        // An empty map can't be panned, so the first marker still fits the view.
        interactive = unitByKey.isNotEmpty(),
        resetViewportOn = recenterKey, // stable across store updates, so pan/zoom survives them
        cameraState = cameraState,
        markerContent = { project, ready ->
            if (ready) {
                markers.forEach { marker ->
                    val unit = unitByKey[marker.key] ?: return@forEach
                    val cd = liveMarkerContentDescription(marker)
                    key(marker.key) {
                        val glidingUnit = rememberGlidingUnit(unit)
                        Box(
                            modifier = Modifier
                                .wrapContentSize()
                                .offset {
                                    val (ux, uy) = glidingUnit()
                                    val o = project(ux, uy)
                                    val half = (LiveMarkerSize / 2).toPx()
                                    val fan = fanOffset(marker.clusterIndex, marker.clusterSize, half)
                                    IntOffset(
                                        (o.x - half + fan.x).roundToInt(),
                                        (o.y - half + fan.y).roundToInt(),
                                    )
                                }
                                .clickable { onMarkerClick(marker) }
                                .clearAndSetSemantics { contentDescription = cd },
                        ) {
                            LiveLocationMarker(marker)
                        }
                    }
                }
            }
        },
    )
}

private class UnitGlide(start: Pair<Double, Double>) {
    private var from by mutableStateOf(start)
    private var to by mutableStateOf(start)
    private var progress by mutableFloatStateOf(1f)

    fun current(): Pair<Double, Double> {
        val t = progress.toDouble()
        return (from.first + (to.first - from.first) * t) to (from.second + (to.second - from.second) * t)
    }

    suspend fun moveTo(target: Pair<Double, Double>, spec: AnimationSpec<Float>) {
        if (target == to) return
        from = current()
        to = target
        progress = 0f
        animate(0f, 1f, animationSpec = spec) { value, _ -> progress = value }
    }
}

@Composable
private fun rememberGlidingUnit(target: Pair<Double, Double>): () -> Pair<Double, Double> {
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val glide = remember { UnitGlide(target) }
    LaunchedEffect(target) { glide.moveTo(target, spec) }
    return glide::current
}

/**
 * Spread for co-located markers: places slot [index] of a group of [size] evenly around a circle of
 * radius ~[markerHalfPx], so overlapping dots fan out and stay individually visible. No spread for a
 * lone marker.
 */
private fun fanOffset(index: Int, size: Int, markerHalfPx: Float): Offset {
    if (size <= 1) return Offset.Zero
    val angle = 2.0 * PI * index / size
    val radius = markerHalfPx * 1.1f
    return Offset(radius * cos(angle).toFloat(), radius * sin(angle).toFloat())
}
