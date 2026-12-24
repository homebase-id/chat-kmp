package id.homebase.core.location.map

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.LayoutDirection
import id.homebase.api.client.location.WebMercator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Generic zoomable, pannable map: an OSM tile basemap plus a caller-supplied overlay. The single
 * shared map core — History traces, the dashboard preview card, Find Device, and the live-location
 * map all render through this, so they share one viewport/zoom/tile heuristic ([MapProjection]).
 *
 * Two overlay slots, both reading the SAME live viewport so they stay pixel-anchored during zoom/pan:
 *  - [onDrawOverlay] — Canvas drawing on top of the tiles (History uses it for trace polylines,
 *    playheads, dwell dots). Receives `project(unitX, unitY) -> Offset`.
 *  - [markerContent] — composables on top of the canvas (the live map uses it for avatar dots).
 *    Receives the same `project` plus `ready` (false until the viewport/canvas are measured). Markers
 *    should position themselves with `Modifier.offset { project(...) }` so a gesture frame re-runs
 *    only placement math — no recomposition, no image reload.
 *
 * Coordinates are Web-Mercator unit space; convert lat/lon with [WebMercator.latLonToUnit].
 *
 * @param bbox unit-space `[minX,minY,maxX,maxY]` to fit on first layout (and re-fit until the first
 *   user gesture); null = nothing to fit yet.
 * @param resetViewportOn when this key changes the user's pan/zoom is dropped and the view re-fits to
 *   [bbox]. History passes its `traces` (new day re-fits); the live map passes `Unit` (preserve
 *   pan/zoom across store updates).
 * @param cameraState optional hoisted camera ([rememberMapCameraState]) for callers that need to
 *   observe the view center or move it programmatically (share-location screen). Null = the map
 *   keeps a private camera; behavior is unchanged.
 */
@Composable
fun TiledMapView(
    bbox: DoubleArray?,
    showMapTiles: Boolean,
    fetchTile: suspend (zoom: Int, x: Int, y: Int) -> ByteArray?,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    resetViewportOn: Any? = Unit,
    onDrawOverlay: (DrawScope.(project: (Double, Double) -> Offset) -> Unit)? = null,
    markerContent: (@Composable (project: (Double, Double) -> Offset, ready: Boolean) -> Unit)? = null,
    cameraState: MapCameraState? = null,
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val camera = cameraState ?: remember { MapCameraState() }
    // A reset key change drops the user's pan/zoom; hold the old view so the re-fit below glides from it.
    val refitFrom = remember(resetViewportOn, camera) {
        camera.isUserPositioned = false
        camera.effective.also { camera.viewport = it }
    }

    // The live viewport is read only in derived state, draw and placement, so a gesture frame
    // redraws the map without recomposing it or the caller's markers.
    val fit = fitViewport(bbox, canvasSize)
    SideEffect { camera.fit = fit }

    val refitSpec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(resetViewportOn, camera) {
        if (refitFrom == null) return@LaunchedEffect
        if (camera.fit == null || camera.animateTo(refitSpec) { camera.fit }) camera.viewport = null
    }

    // ── Tile layer state ──
    val tileBitmaps = remember { mutableStateMapOf<MapTileKey, ImageBitmap>() }
    val pendingTiles = remember { mutableSetOf<MapTileKey>() }
    val tileAlpha = remember { mutableStateMapOf<MapTileKey, Float>() }
    val tileFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val scope = rememberCoroutineScope()
    val visibleTiles by remember(camera, showMapTiles) {
        derivedStateOf {
            val viewport = camera.effective
            if (showMapTiles && viewport != null && canvasSize != IntSize.Zero) {
                visibleTileKeys(viewport, canvasSize)
            } else emptyList()
        }
    }
    LaunchedEffect(visibleTiles, showMapTiles) {
        if (!showMapTiles) return@LaunchedEffect
        // Fetches outlive this effect: a camera glide restarts it every frame, which would drop each
        // tile before it lands. Failures are retried on the next restart.
        for (key in visibleTiles) {
            if (tileBitmaps.containsKey(key) || !pendingTiles.add(key)) continue
            scope.launch {
                try {
                    val bytes = fetchTile(key.zoom, key.x, key.y)
                    val bitmap = bytes?.let { runCatching { it.decodeToImageBitmap() }.getOrNull() }
                    if (bitmap != null) {
                        tileAlpha[key] = 0f
                        tileBitmaps[key] = bitmap
                        animate(0f, 1f, animationSpec = tileFadeSpec) { value, _ -> tileAlpha[key] = value }
                    }
                } finally {
                    tileAlpha.remove(key)
                    pendingTiles.remove(key)
                }
            }
        }
    }

    val gestureModifier = if (!interactive) Modifier else {
        val zoomSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        Modifier
            .pointerInput(camera, zoomSpec) {
                detectTapGestures(onDoubleTap = { tap ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        camera.zoomAround(tap - size.center.toOffset(), 2f, zoomSpec)
                    }
                })
            }
            .pointerInput(camera) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    camera.stopMotion()
                    val velocity = VelocityTracker()
                    var pastSlop = false
                    var multiTouch = false
                    var slopPan = Offset.Zero
                    var slopZoom = 1f
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1) multiTouch = true
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (!pastSlop) {
                            slopZoom *= zoom
                            slopPan += pan
                            val span = event.calculateCentroidSize(useCurrent = false)
                            pastSlop = abs(1 - slopZoom) * span > viewConfiguration.touchSlop ||
                                slopPan.getDistance() > viewConfiguration.touchSlop
                        }
                        // The lift event has no pointer pressed across it, so its centroid is Unspecified (NaN).
                        if (pastSlop && (zoom != 1f || pan != Offset.Zero)) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            camera.applyGesture(centroid - size.center.toOffset(), pan, zoom)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        event.changes.firstOrNull { it.id == down.id }?.let(velocity::addPointerInputChange)
                    } while (event.changes.any { it.pressed })
                    if (pastSlop && !multiTouch) {
                        val v = velocity.calculateVelocity()
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { camera.fling(v) }
                    }
                }
            }
    }

    val tileFilter = if (mapTilesDark()) DarkTileFilter else null
    Box(modifier = modifier.fillMaxSize().onSizeChanged { canvasSize = it }.then(gestureModifier)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val vp = camera.effective ?: return@Canvas
            fun project(ux: Double, uy: Double): Offset = vp.toPx(ux, uy, size.width, size.height)

            // ── Basemap tiles (under the overlay) ──
            fun drawTile(key: MapTileKey, bitmap: ImageBitmap, srcOffset: IntOffset, srcSize: IntSize, alpha: Float) {
                val b = WebMercator.tileToUnitBounds(key.x, key.y, key.zoom)
                val topLeft = project(b[0], b[1])
                val bottomRight = project(b[2], b[3])
                drawImage(
                    image = bitmap,
                    srcOffset = srcOffset,
                    srcSize = srcSize,
                    dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                    dstSize = IntSize(
                        width = (bottomRight.x - topLeft.x).roundToInt().coerceAtLeast(1),
                        height = (bottomRight.y - topLeft.y).roundToInt().coerceAtLeast(1),
                    ),
                    alpha = alpha,
                    colorFilter = tileFilter,
                )
            }
            fun drawWhole(key: MapTileKey, bitmap: ImageBitmap) =
                drawTile(key, bitmap, IntOffset.Zero, IntSize(bitmap.width, bitmap.height), tileAlpha[key] ?: 1f)

            // A zoom-level change asks for tiles not fetched yet; stand in the cached parent (zooming
            // in) or children (zooming out) until they land.
            for (key in visibleTiles) {
                val bitmap = tileBitmaps[key]
                if (bitmap != null) {
                    drawWhole(key, bitmap)
                    continue
                }
                ancestorTile(key) { tileBitmaps[it]?.width }?.let {
                    drawTile(key, tileBitmaps.getValue(it.key), it.srcOffset, it.srcSize, tileAlpha[it.key] ?: 1f)
                }
                for (child in key.children()) tileBitmaps[child]?.let { drawWhole(child, it) }
            }

            // ── Caller overlay (traces, playheads, dwell dots, …) ──
            onDrawOverlay?.invoke(this) { ux, uy -> project(ux, uy) }
        }

        // ── Composable marker overlay (avatar dots, …) ──
        if (markerContent != null) {
            val hasViewport by remember(camera) { derivedStateOf { camera.effective != null } }
            val ready = hasViewport && canvasSize != IntSize.Zero
            val w = canvasSize.width.toFloat()
            val h = canvasSize.height.toFloat()
            // The canvas is drawn in absolute pixels; an RTL parent would mirror every marker off its spot.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(modifier = Modifier.matchParentSize()) {
                    markerContent({ ux, uy ->
                        camera.effective?.toPx(ux, uy, w, h) ?: Offset.Zero
                    }, ready)
                }
            }
        }
    }
}

/** True when [TiledMapView] tints its tiles dark, so overlays should use dark-ground colours. */
@Composable
fun mapTilesDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

// Inverts lightness but keeps hue (CSS invert + hue-rotate 180deg) into 12%..85%, so OSM's light
// tiles read as a dark map: water stays blue, parks green, roads stay a shade above the ground.
private val DarkTileFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.419f, -1.044f, -0.105f, 0f, 216.8f,
            -0.311f, -0.314f, -0.105f, 0f, 216.8f,
            -0.311f, -1.044f, 0.625f, 0f, 216.8f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)
