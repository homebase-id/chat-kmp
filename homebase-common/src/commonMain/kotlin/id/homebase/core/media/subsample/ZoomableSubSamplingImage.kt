package id.homebase.core.media.subsample

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import kotlin.math.roundToInt
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import com.github.panpf.zoomimage.compose.zoom.platformDefaultReverseMouseWheelScale
import kotlinx.coroutines.coroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import androidx.compose.ui.platform.LocalViewConfiguration
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.size.Size
import com.github.panpf.zoomimage.CoilZoomAsyncImage
import com.github.panpf.zoomimage.compose.zoom.ZoomableState
import com.github.panpf.zoomimage.zoom.GestureType
import com.github.panpf.zoomimage.rememberCoilZoomState
import id.homebase.core.HomebaseConstants
import id.homebase.core.avatars.rememberPublicAvatarUrl
import co.touchlab.kermit.Logger
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.image.HdrPhotoOverlay
import id.homebase.core.image.HdrWindowEffect
import id.homebase.core.image.ImageSize
import id.homebase.core.image.LocalFileImage
import id.homebase.core.image.carriesGainmap
import id.homebase.core.image.forFullScreen
import id.homebase.core.image.fullScreenImageRequest
import kotlinx.collections.immutable.persistentListOf
import org.koin.compose.koinInject

@Composable
fun ZoomableSubSamplingImage(
    source: SubSamplingImageSource,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onTap: (() -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    onLoaded: (() -> Unit)? = null,
    onError: (() -> Unit)? = null,
    // Fires with `true` once the user pinches past fit and `false` when the
    // transform returns to fit. Lets a host (e.g. a Moments carousel pager)
    // disable page-swiping while a photo is zoomed so panning a zoomed image
    // doesn't flip pages. Off by default — most callers ignore zoom state.
    onZoomedChanged: ((Boolean) -> Unit)? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    sharedContentStateKey: String? = null,
    /**
     * The photo's aspect (w/h), for a viewer whose tiles are cropped: its flight is then a box of the photo's shape
     * drawn cropped, so the tile uncrops into the whole photo, while the zoomable stays full screen. Null flies the
     * whole viewer from the tile.
     */
    heroContentAspect: Float? = null,
    /** Which end of its flight this photo is: a screen's own zoomable photo is its viewer's tile. */
    flightEnd: FlightEnd = FlightEnd.Viewer,
    /** Its tile is round (an avatar): the photo's corners round into it as it flies there. */
    roundTile: Boolean = false,
    /** Full-screen viewers set this on the page in view, so a photo with a gain map is shown in HDR. */
    showsHdr: Boolean = false,
    /**
     * Drawn under the photo, such as a Live Photo's clip, with a modifier that places it where the photo is displayed. The
     * photo stays on top so it keeps every gesture, and [photoAlpha] uncovers what's under it.
     */
    underPhoto: (@Composable (placed: Modifier) -> Unit)? = null,
    photoAlpha: () -> Float = { 1f },
    /** Not [WheelZoom.Plain] where the wheel also scrolls something, a list or a pager, so the two don't fight. */
    wheelZoom: WheelZoom = WheelZoom.Plain,
) {
    val coilImageLoader: ImageLoader = koinInject()
    val homebaseImageLoader: HomebaseImageLoader = koinInject()
    val generators = remember(homebaseImageLoader) {
        persistentListOf(HomebaseSubsamplingImageGenerator(homebaseImageLoader))
    }
    val zoomState = rememberCoilZoomState(subsamplingImageGenerators = generators)
    zoomState.zoomable.setKeepTransformWhenSameAspectRatioContentSizeChanged(true)
    val tapScope = rememberCoroutineScope()
    val doubleTapTimeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var pendingTap by remember { mutableStateOf<Job?>(null) }
    var lastDoubleTap by remember { mutableStateOf<TimeMark?>(null) }
    zoomState.zoomable.setDisabledGestureTypes(
        (if (onDoubleTap != null) GestureType.DOUBLE_TAP_SCALE else 0) or
            (if (wheelZoom == WheelZoom.Plain) 0 else GestureType.MOUSE_WHEEL_SCALE),
    )

    // Preserve the user's pinch zoom when the base painter swaps size (cached
    // thumbnail placeholder -> full image) — a content-size change the library's
    // strict same-aspect-ratio check usually treats as "not a thumbnail" and
    // resets to fit.
    PreserveUserZoomAcrossContentSizeChange(zoomState.zoomable)

    if (onZoomedChanged != null) {
        ReportZoomedState(zoomState.zoomable, onZoomedChanged)
    }

    val platformContext = LocalPlatformContext.current
    val windowSize = LocalWindowInfo.current.containerSize
    var remoteFailed by remember(source) { mutableStateOf(false) }
    val model: Any? = when (source) {
        is SubSamplingImageSource.Remote -> {
            val imageData = source.imageData
            val request = remember(imageData, platformContext, windowSize) {
                if (windowSize.width > 0 && windowSize.height > 0) {
                    // Pin the base decode to the window size so a press-time
                    // prefetch and this request share one Coil memory-cache entry
                    // — a cold open then hits the already-decoded bitmap.
                    fullScreenImageRequest(
                        platformContext, imageData, Size(windowSize.width, windowSize.height)
                    )
                } else {
                    imageData
                }
            }
            source.standIn?.takeIf { remoteFailed } ?: request
        }
        is SubSamplingImageSource.LocalFile -> source.filePath
        is SubSamplingImageSource.Avatar -> rememberPublicAvatarUrl(source.odinId)
    }

    var imageLoaded by remember(model) { mutableStateOf(false) }
    var hasGainmap by remember(model) { mutableStateOf(false) }
    HdrWindowEffect(active = showsHdr && hasGainmap)
    val encodedPhoto: suspend () -> ByteArray? = remember(model, windowSize) {
        {
            if (source is SubSamplingImageSource.Remote && model !is String) {
                homebaseImageLoader.loadEncoded(source.imageData.forFullScreen(), ImageSize(windowSize.width, windowSize.height))?.bytes
            } else {
                null
            }
        }
    }
    val localPhoto = (model as? String)?.takeIf { source !is SubSamplingImageSource.Avatar }

    // Cross-fade the sharp image in over the placeholder so the unavoidable
    // decode (a 6 MB JPEG can take a few hundred ms on older devices) reads as a
    // smooth focus-pull instead of an abrupt pop. (Modifier.blur is API 31+, so
    // a blur-up isn't available on older devices; a cross-fade is.) A local original
    // loads fast, so it is shown at full opacity (no fade).
    // Read in the draw phase and through derivedStateOf, so the fade doesn't recompose the viewer per frame.
    val sharpAlpha = animateFloatAsState(
        targetValue = if (imageLoaded) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "sharpFade",
    )
    val isRemote = source is SubSamplingImageSource.Remote
    // A remote photo fades in over its bridge; a local one replaces it when decoded.
    val showPlaceholder by remember(isRemote, model) { derivedStateOf { if (isRemote) sharpAlpha.value < 1f else !imageLoaded } }

    val heroAspect = heroContentAspect?.takeIf {
        it.isFinite() && it > 0f && sharedContentStateKey != null && sharedTransitionScope != null && animatedVisibilityScope != null
    }
    val flying = heroAspect != null && !animatedVisibilityScope!!.transition.landed
    // Taken at each flight's start: a zoomed photo isn't where the stand-in would start, so it fades with the viewer.
    val standInFlies = remember(flying) {
        Snapshot.withoutReadObservation { zoomState.zoomable.userTransform.scaleX <= USER_SCALE_EPSILON }
    }

    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val outerModifier = modifier.fillMaxSize().let { base ->
        if (onDoubleTap == null) base else base.passiveDoubleTap {
            pendingTap?.cancel()
            lastDoubleTap = TimeSource.Monotonic.markNow()
            currentOnDoubleTap?.invoke()
        }
    }
    Box(modifier = outerModifier) {
        // One call site whatever the hero, so a Vault photo whose aspect arrives late keeps its pinch and decode.
        Box(
            if (heroAspect != null) {
                // Full screen, where pinches reach the margins, and hidden while the stand-in flies.
                Modifier.fillMaxSize().graphicsLayer { alpha = if (flying && standInFlies) 0f else 1f }
            } else {
                // The whole viewer flies: a separate element would leave this copy fading in full size behind it.
                Modifier.fillMaxSize().fullScreenImageSharedBounds(sharedContentStateKey, sharedTransitionScope, animatedVisibilityScope, flightEnd)
            },
        ) {
            // While the full-resolution payload downloads, show a thumbnail
            // (loadFullPayload = false) as the bridge under the cross-fade.
            // HomebaseImage paints the already-decoded list/grid tile for this image
            // synchronously on the first frame — its thumbnail cache key is
            // size-independent, so the tile the user just tapped is reused as a
            // placeholder — then sharpens to a screen-resolution server thumbnail.
            // So the bridge is the sharp tile, not the ~20px embedded blur, and there
            // is no low-res-to-sharp jump. A local file is already the original on
            // disk, so the image below loads it directly with no intermediate fetch.
            val displayedRect = { zoomState.zoomable.contentDisplayRectF }
            // The displayed rect is empty until the photo has loaded.
            if (imageLoaded) underPhoto?.invoke(Modifier.placedAt(displayedRect))
            if (showPlaceholder) {
                val under = Modifier.fillMaxSize().graphicsLayer { alpha = photoAlpha() }
                when (source) {
                    is SubSamplingImageSource.Remote -> TileThumbnail(source, ContentScale.Fit, under)
                    // The tile's copy, in memory, when this photo flies whole from a tile hidden for the flight.
                    is SubSamplingImageSource.LocalFile ->
                        if (heroAspect == null && flightEnd == FlightEnd.Viewer && sharedContentStateKey != null && sharedTransitionScope != null) {
                            LocalFileImage(source.filePath, contentDescription = null, under, ContentScale.Fit)
                        }
                    is SubSamplingImageSource.Avatar -> AsyncImage(model, contentDescription = null, coilImageLoader, under, contentScale = ContentScale.Fit)
                }
            }
            CoilZoomAsyncImage(
                model = model,
                contentDescription = contentDescription,
                imageLoader = coilImageLoader,
                modifier = Modifier.fillMaxSize()
                    .then(if (wheelZoom == WheelZoom.WithCommand) Modifier.commandWheelZoom(zoomState.zoomable) else Modifier)
                    .graphicsLayer { alpha = (if (isRemote) sharpAlpha.value else 1f) * photoAlpha() },
                contentScale = ContentScale.Fit,
                zoomState = zoomState,
                scrollBar = null,
                onSuccess = { success ->
                    // Not for a local stand-in after the server's copy failed, here or in onError.
                    if (source is SubSamplingImageSource.Remote && model !is String) {
                        val shown = source.imageData.forFullScreen()
                        val image = success.result.image
                        Logger.i(tag = TAG) {
                            "full screen ${shown.fileId}/${shown.payloadKey}: ${if (shown.loadFullPayload) "original" else "largest thumbnail"} " +
                                "(${shown.payloadContentType}, ${shown.payloadBytes} bytes) decoded ${image.width}x${image.height} " +
                                "for a ${windowSize.width}x${windowSize.height} window, from ${success.result.dataSource}"
                        }
                    }
                    hasGainmap = carriesGainmap(success.result.image)
                    imageLoaded = true
                    onLoaded?.invoke()
                },
                onError = { error ->
                    if (source is SubSamplingImageSource.Remote && model !is String) {
                        val shown = source.imageData.forFullScreen()
                        Logger.w(tag = TAG, throwable = error.result.throwable) {
                            "full screen ${shown.fileId}/${shown.payloadKey}: ${shown.payloadContentType} didn't load"
                        }
                    }
                    if (source is SubSamplingImageSource.Remote && source.standIn != null && !remoteFailed) {
                        remoteFailed = true
                    } else {
                        onError?.invoke()
                    }
                },
                onTap = onTap?.let { callback ->
                    { _: Offset ->
                        if (onDoubleTap == null) {
                            callback()
                        } else if (lastDoubleTap?.elapsedNow()?.let { it < DOUBLE_TAP_ECHO } != true) {
                            pendingTap?.cancel()
                            pendingTap = tapScope.launch {
                                delay(doubleTapTimeout)
                                callback()
                            }
                        }
                    }
                },
            )
            // A native view can't follow the Compose fade or the shared-element flight, so it waits for both to end.
            val settled by rememberFadeSettled(sharpAlpha, animatedVisibilityScope)
            HdrPhotoOverlay(
                active = showsHdr && imageLoaded && settled,
                encoded = encodedPhoto,
                path = localPhoto,
                displayedRect = displayedRect,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (heroAspect != null && standInFlies) {
            FlightStandIn(heroAspect, sharedContentStateKey!!, sharedTransitionScope!!, animatedVisibilityScope!!, shows = flying, end = flightEnd, roundTile = roundTile) {
                FlightImage(source, model, coilImageLoader)
            }
        }
    }
}

/** The photo the tile shows, cropped into the stand-in's box of the photo's shape, which shows it whole. */
@Composable
private fun FlightImage(source: SubSamplingImageSource, model: Any?, imageLoader: ImageLoader) {
    when (source) {
        is SubSamplingImageSource.Remote -> TileThumbnail(source, ContentScale.Crop, Modifier.fillMaxSize())
        is SubSamplingImageSource.LocalFile -> LocalFileImage(source.filePath, contentDescription = null, Modifier.fillMaxSize(), ContentScale.Crop)
        is SubSamplingImageSource.Avatar -> AsyncImage(
            model = model,
            imageLoader = imageLoader,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

// The tile's thumbnail, which the tile just drew, so it is in memory for the first frame.
@Composable
private fun TileThumbnail(source: SubSamplingImageSource.Remote, contentScale: ContentScale, modifier: Modifier) {
    HomebaseImage(
        imageData = remember(source.imageData) { source.imageData.copy(loadFullPayload = false) },
        standIn = source.standIn,
        stepUpToPayload = false,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier,
    )
}

// The flying box and its corners share it, so the corners round in step with the box.
private fun <T> flightSpec() = tween<T>(HomebaseConstants.Animation.CHAT_IMAGE_FULL_SCREEN_TRANSITION_DURATION, easing = FastOutSlowInEasing)

/** Whether a viewer's open or close has ended; until then its photo is in flight. Not isRunning: on an open's first frame it isn't running yet. */
val Transition<EnterExitState>.landed: Boolean
    get() = currentState == EnterExitState.Visible && targetState == EnterExitState.Visible

/** A viewer shown without a transition has landed. */
val AnimatedVisibilityScope?.landed: Boolean get() = this?.transition?.landed ?: true

/**
 * A photo flying between its tile and a viewer that waits hidden: a box of the photo's shape, or the whole viewer
 * when that isn't known, always there so a close has bounds to fly from, drawn by [image] only while it [shows].
 */
@Composable
fun FlightStandIn(
    aspect: Float?,
    sharedKey: String,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    shows: Boolean,
    end: FlightEnd = FlightEnd.Viewer,
    roundTile: Boolean = false,
    image: @Composable () -> Unit,
) {
    // Corner radius over the box's short side: half is round.
    val roundness = if (roundTile) {
        animatedVisibilityScope.transition.animateFloat(
            transitionSpec = { flightSpec() },
            label = "tileCorners",
        ) { if (it == EnterExitState.Visible) 0f else 0.5f }
    } else {
        null
    }
    Box(
        (aspect?.let { Modifier.photoAspectBox(it) } ?: Modifier.fillMaxSize())
            .fullScreenImageSharedBounds(sharedKey, sharedTransitionScope, animatedVisibilityScope, end)
            .then(
                if (roundness == null) Modifier else Modifier.graphicsLayer {
                    shape = RoundedCornerShape(size.minDimension * roundness.value)
                    clip = true
                },
            ),
    ) {
        if (shows) image()
    }
}

/** The photo's Fit rect in a full-screen viewer: a centred box of its shape, which a cropped image fills with the whole photo. */
fun Modifier.photoAspectBox(aspect: Float): Modifier = fillMaxSize().wrapContentSize().aspectRatio(aspect)

/** How one end of the image hero draws while the flight runs. */
enum class FlightEnd {
    /** Hidden while it runs, back as it lands. */
    Tile,

    /** Drawn alone, opaque. */
    Viewer,

    /** Fades with its other end, where the two can't draw the same picture: a cropped tile of a photo whose shape isn't known. */
    CrossFade;

    companion object {
        /** A cropped tile flies as one copy only when the photo's shape is known, so its viewer's end can uncrop it. */
        fun ofTile(aspect: Float?) = if (aspect != null) Tile else CrossFade

        fun ofViewer(aspect: Float?) = if (aspect != null) Viewer else CrossFade
    }
}

/**
 * Both ends of the image hero, the tile or bubble and the viewer, so they pair up. No-op without the key or a scope.
 * Only the [FlightEnd.Viewer] end is drawn while the flight runs: each end is sized by its own screen's transition,
 * so two drawn together can disagree. Both ends of a pair must be given matching [end]s.
 */
@Composable
fun Modifier.fullScreenImageSharedBounds(
    sharedContentStateKey: String?,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    end: FlightEnd = FlightEnd.Tile,
): Modifier {
    if (sharedContentStateKey == null || sharedTransitionScope == null || animatedVisibilityScope == null) {
        return this
    }
    return with(sharedTransitionScope) {
        val state = rememberSharedContentState(key = sharedContentStateKey)
        val fades = end == FlightEnd.CrossFade
        this@fullScreenImageSharedBounds.sharedBounds(
            state,
            animatedVisibilityScope = animatedVisibilityScope,
            boundsTransform = { _, _ -> flightSpec() },
            enter = if (fades) fadeIn() else EnterTransition.None,
            exit = if (fades) fadeOut() else ExitTransition.None,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
        ).then(
            // By the transition's own state, not a clock: a flight turned round mid-air runs longer than its duration.
            if (end == FlightEnd.Tile) Modifier.graphicsLayer { alpha = if (state.isMatchFound && isTransitionActive) 0f else 1f } else Modifier,
        )
    }
}

@Composable
internal fun rememberFadeSettled(
    alpha: State<Float>,
    animatedVisibilityScope: AnimatedVisibilityScope?,
): State<Boolean> = remember(alpha, animatedVisibilityScope) {
    derivedStateOf { alpha.value == 1f && animatedVisibilityScope?.transition?.isRunning != true }
}

/**
 * Re-applies the user's zoom/pan after the zoomimage library resets the
 * transform on a base-painter size change (e.g. cached thumbnail → full image).
 *
 * The library keeps the transform across a content-size change only when its
 * `isThumbnailWithSize` check passes (a strict ±2px reconstruction test), so a
 * thumbnail whose aspect ratio is even slightly off the original triggers a
 * reset-to-fit and discards the user's pinch. The user's zoom is expressed
 * relative to the (re-fitted) base, so it is invariant to the content's pixel
 * size: capture it on every stable frame and, when the library resets it on a
 * size change, restore the same visible region at the same relative scale.
 */
@Composable
private fun PreserveUserZoomAcrossContentSizeChange(zoomable: ZoomableState) {
    LaunchedEffect(zoomable) {
        var prevContentSize = IntSize.Zero
        var stashedUserScale = 1f
        var stashedCenterFractionX = 0.5f
        var stashedCenterFractionY = 0.5f
        snapshotFlow {
            ContentZoomSample(
                contentSize = zoomable.contentSize,
                userScale = zoomable.userTransform.scaleX,
                baseScale = zoomable.baseTransform.scaleX,
                visibleCenterX = zoomable.contentVisibleRectF.center.x,
                visibleCenterY = zoomable.contentVisibleRectF.center.y,
            )
        }.collect { sample ->
            val size = sample.contentSize
            if (size != prevContentSize) {
                val bothNonEmpty = prevContentSize.width > 0 && prevContentSize.height > 0 &&
                    size.width > 0 && size.height > 0
                // Restore only when the user had zoomed (stashed > 1) AND the
                // library actually reset it (current ≈ 1). If the library kept
                // the transform (exact-ratio case), current is still > 1 and we
                // leave it untouched — no redundant work, no flash.
                if (bothNonEmpty &&
                    stashedUserScale > USER_SCALE_EPSILON &&
                    sample.userScale <= USER_SCALE_EPSILON &&
                    sample.baseScale > 0f
                ) {
                    zoomable.locate(
                        contentPoint = Offset(
                            x = stashedCenterFractionX * size.width,
                            y = stashedCenterFractionY * size.height,
                        ),
                        targetScale = sample.baseScale * stashedUserScale,
                        animated = false,
                    )
                }
                prevContentSize = size
            } else if (size.width > 0 && size.height > 0) {
                // Stable content size: keep the latest user zoom/pan stashed so
                // it survives the next size change.
                if (sample.userScale > USER_SCALE_EPSILON) {
                    stashedUserScale = sample.userScale
                    stashedCenterFractionX = (sample.visibleCenterX / size.width).coerceIn(0f, 1f)
                    stashedCenterFractionY = (sample.visibleCenterY / size.height).coerceIn(0f, 1f)
                } else {
                    stashedUserScale = 1f
                }
            }
        }
    }
}

private data class ContentZoomSample(
    val contentSize: IntSize,
    val userScale: Float,
    val baseScale: Float,
    val visibleCenterX: Float,
    val visibleCenterY: Float,
)

/**
 * Reports whether the user has zoomed past fit (user scale > 1). The visible
 * region is `baseTransform * userTransform`; only the user transform reflects a
 * pinch, so a base-painter size change that re-fits the image doesn't read as a
 * zoom. snapshotFlow already dedups, so [onZoomedChanged] only fires on the 1↔n
 * crossing. Reports `false` on dispose so a host re-enables paging if this page
 * scrolls off while still zoomed.
 */
@Composable
private fun ReportZoomedState(
    zoomable: ZoomableState,
    onZoomedChanged: (Boolean) -> Unit,
) {
    val latestCallback by rememberUpdatedState(onZoomedChanged)
    DisposableEffect(zoomable) {
        onDispose { latestCallback(false) }
    }
    LaunchedEffect(zoomable) {
        snapshotFlow { zoomable.userTransform.scaleX > USER_SCALE_EPSILON }
            .collect { latestCallback(it) }
    }
}

private const val USER_SCALE_EPSILON = 1.01f
private val DOUBLE_TAP_ECHO = 150.milliseconds

private fun Modifier.passiveDoubleTap(onDoubleTap: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
        withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        } ?: return@awaitEachGesture
        if (waitForUpOrCancellation(PointerEventPass.Initial) != null) onDoubleTap()
    }
}

// Fills the container and places the child at the rect, which outgrows the container once zoomed.
private fun Modifier.placedAt(rect: () -> Rect): Modifier = clipToBounds().layout { measurable, constraints ->
    val r = rect()
    val size = { side: Float -> side.roundToInt().coerceIn(0, MAX_PLACED_SIDE) }
    val placeable = measurable.measure(Constraints.fixed(size(r.width), size(r.height)))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(r.left.roundToInt(), r.top.roundToInt()) }
}

// Constraints can't hold two sides both above this.
private const val MAX_PLACED_SIDE = 32_766

private const val TAG = "FullScreenImage"

enum class WheelZoom {
    /** The wheel zooms. */
    Plain,

    /** Only the wheel with ⌘ (Ctrl off a Mac) held zooms; the plain wheel is left to what's around the photo. */
    WithCommand,

    /** The wheel never zooms. */
    Off,
}

private fun Modifier.commandWheelZoom(zoomable: ZoomableState): Modifier = pointerInput(zoomable) {
    coroutineScope {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                if (!event.keyboardModifiers.isMetaPressed && !event.keyboardModifiers.isCtrlPressed) continue
                val change = event.changes.firstOrNull() ?: continue
                val reverse = if (platformDefaultReverseMouseWheelScale() != zoomable.reverseMouseWheelScale) -1f else 1f
                val target = zoomable.mouseWheelScaleCalculator.calculateScale(zoomable.transform.scaleX, change.scrollDelta.y * reverse)
                val at = zoomable.touchPointToContentPointF(change.position)
                // Consumed, so the pager or list around the photo doesn't also scroll.
                event.changes.forEach { it.consume() }
                launch { zoomable.scale(targetScale = target, animated = false, centroidContentPointF = at) }
            }
        }
    }
}
