package id.homebase.core.ui.screens.moments.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.core.util.supportsHoverActions
import id.homebase.resources.MR
import id.homebase.resources.media_carousel_next
import id.homebase.resources.media_carousel_previous
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

private val DotSize = 6.dp
private val DotSpacing = 4.dp

/**
 * Standardised portrait aspect for multi-payload moment carousels. Mirrors
 * Instagram's "portrait" carousel post (1080×1350 = 4:5). Every page is drawn
 * whole inside this shape, so a landscape first item no longer forces every
 * subsequent portrait item into a short wide letterbox.
 */
private const val CarouselAspectRatio = 4f / 5f

/**
 * Instagram-style horizontal swipe carousel for moments whose payload set has
 * more than one media item. Used by [MomentMediaGallery] in the feed when
 * `payloads.size > 1`. Single-payload moments keep the existing aspect-fitted
 * single-cell rendering (see `SingleImageLayout` / `MomentInlineVideoTile`).
 *
 * Aspect ratio: a Moments carousel renders into a standardised [CarouselAspectRatio]
 * (4:5 portrait), and each photo is drawn whole (Fit) inside it. We deliberately do NOT
 * lock to the first payload's natural ratio — that produced very short rows
 * for landscape-first moments and crushed subsequent portrait items into the
 * same short letterbox. The trade-off: a landscape image in a portrait
 * carousel is letterboxed; for users who care, they can post a
 * single-payload moment which keeps its natural aspect via [SingleImageLayout].
 * The feed (non-null minAspect) instead sizes the frame from the first item, clamped, as Instagram does.
 *
 * Videos: the page renders [MomentInlineVideoTile] in place, so the user can
 * play any video without leaving the feed. Only one video plays at a time per
 * moment — swiping to a different page resets the internal playing-key state,
 * pausing whatever was active. (Cross-card pause-on-scroll-out is handled by
 * LazyColumn disposing off-screen items, which tears down the player.)
 */
@Composable
fun MomentMediaCarousel(
    payloads: List<PayloadDescriptor>,
    fileId: Uuid,
    driveId: Uuid,
    previewThumbnail: EmbeddedThumb?,
    keyHeader: KeyHeader,
    isEncrypted: Boolean,
    messageId: Uuid,
    downloadingFiles: Set<String>,
    isUploading: Boolean,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onMediaClick: ((PayloadDescriptor) -> Unit)?,
    onMediaLongPress: ((PayloadDescriptor, Offset) -> Unit)?,
    onDoubleTap: (() -> Unit)?,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    modifier: Modifier = Modifier,
    // True when the host moment is the most-centred video card in the feed.
    // Drives Instagram-style autoplay: the current page autoplays if it is
    // a video, pauses on page-change to a non-video, and resumes if the
    // user swipes back. Clears when the parent says the card is no longer
    // active (scroll off → autoplay disengages → LazyColumn eventually
    // disposes the tile and tears the player down).
    autoplayActive: Boolean = false,
    // Fires with the payload key of whichever page is currently centred so
    // the host can pass it to the tap-into-detail navigation — opening the
    // detail at the page the user was looking at, not always page 0.
    onVisiblePayloadChanged: (String) -> Unit = {},
    onVideoTap: ((PayloadDescriptor) -> Unit)? = null,
    // Force the whole video frame to show (fit) instead of crop-to-fill —
    // set while the host card is shrunk for the comments sheet.
    fitToContent: Boolean = false,
    // Feed only: the frame takes the first item's aspect, clamped to [minAspect, MaxFeedPhotoAspect], letterboxed
    // in black, with no inline zoom (it would also take the desktop mouse wheel from the list).
    minAspect: Float? = null,
    peer: PeerFileRef?,
) {
    if (payloads.isEmpty()) return

    val pagerState = rememberPagerState(pageCount = { payloads.size })
    // Moments: the standardised portrait container, see [CarouselAspectRatio].
    val aspect = if (minAspect == null) CarouselAspectRatio
    else (aspectRatioFor(payloads[0]) ?: CarouselAspectRatio).coerceIn(minAspect, MaxFeedPhotoAspect)
    val enableZoom = minAspect == null

    // Only one tile in the carousel can be in the playing state at a time.
    // Keyed by payload key — cleared when the user swipes to a different page
    // so the previous video pauses without the user having to tap again.
    var playingPayloadKey by remember(messageId) { mutableStateOf<String?>(null) }

    // Set while the centred photo is pinched past fit. Disables page-swiping
    // so panning a zoomed photo doesn't flip carousel pages; clears (and paging
    // resumes) when the photo returns to fit or the page scrolls off.
    var zoomedPageActive by remember(messageId) { mutableStateOf(false) }

    // Two modes share this effect:
    //   - autoplayActive=true (card is the visible / active card): autoplay
    //     the current page if it's a video; clear on swipe-to-non-video.
    //   - autoplayActive=false (card is in the feed but not the active one):
    //     don't drive playback automatically, but DO clear playingPayloadKey
    //     whenever the user manually swipes pages, so a manually-played
    //     video on page N pauses when page N+1 scrolls in.
    // snapshotFlow dedups via structural equality, so emissions only land
    // when the active key actually changes — no per-frame churn on scroll.
    LaunchedEffect(pagerState, payloads, messageId) {
        snapshotFlow { pagerState.currentPage }.collect { idx ->
            payloads.getOrNull(idx)?.key?.let(onVisiblePayloadChanged)
        }
    }

    LaunchedEffect(pagerState, payloads, autoplayActive, messageId) {
        Logger.d(tag = "MomentVideo") {
            "carousel autoplay watcher: messageId=$messageId autoplayActive=$autoplayActive payloadCount=${payloads.size}"
        }
        if (!autoplayActive) {
            snapshotFlow { pagerState.currentPage }.collect { _ ->
                playingPayloadKey = null
            }
            return@LaunchedEffect
        }
        snapshotFlow {
            val payload = payloads.getOrNull(pagerState.currentPage)
                ?: return@snapshotFlow null
            if (payload.isVideo()) payload.key else null
        }.collect { autoplayKey ->
            Logger.d(tag = "MomentVideo") {
                "carousel autoplay engage: messageId=$messageId page=${pagerState.currentPage} key=${autoplayKey ?: "<no-video>"}"
            }
            playingPayloadKey = autoplayKey
        }
    }

    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    // When shrunk for the comments sheet the host gives us an explicit (1/3)
    // height — fill it instead of re-imposing the standardised carousel aspect,
    // which would otherwise keep the carousel at its full width/aspect height
    // and ignore the band (the single-image and video paths already honor this).
    Box(
        modifier = when {
            fitToContent -> modifier.fillMaxSize()
            minAspect == null -> modifier.fillMaxWidth().aspectRatio(aspect)
            // Same screenful height cap as a single feed photo.
            else -> {
                val maxHeight = feedMediaMaxHeight()
                modifier.fillMaxWidth().layout { measurable, constraints ->
                    val height = minOf((constraints.maxWidth / aspect).roundToInt(), maxHeight.roundToPx())
                    val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
            }
        }
            // Media-viewer black, not a theme role, so the letterbox reads as part of the media block.
            .then(if (minAspect != null) Modifier.background(Color.Black) else Modifier)
            .hoverable(hoverSource),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            // Keep neighbours in composition so encrypted-image fetch + video
            // descriptor prep finishes before the user lands on the page —
            // arrival should feel instant, not "blank tile that loads in."
            beyondViewportPageCount = 1,
            // Suspend page-swiping while a photo is zoomed so panning the
            // zoomed image doesn't flip pages; resumes at fit.
            userScrollEnabled = !zoomedPageActive,
            // Match the visual pattern of the existing single-cell renderers
            // (no inter-page gap on the moment card). If we want IG-style
            // 4dp "peek" gaps, add `pageSpacing = 4.dp` here.
        ) { pageIndex ->
            val payload = payloads[pageIndex]
            if (payload.isVideo()) {
                MomentInlineVideoTile(
                    payload = payload,
                    fileId = fileId,
                    driveId = driveId,
                    keyHeader = keyHeader,
                    isEncrypted = isEncrypted,
                    peer = peer,
                    previewThumbnail = payload.previewThumbnail?.toEmbeddedThumb()
                        ?: previewThumbnail,
                    isUploading = isUploading,
                    isPlaying = playingPayloadKey == payload.key,
                    onPlayTap = {
                        if (onVideoTap != null) {
                            onVideoTap(payload)
                        } else {
                            playingPayloadKey = if (playingPayloadKey == payload.key) {
                                null
                            } else {
                                payload.key
                            }
                        }
                    },
                    onDoubleTap = onDoubleTap ?: {},
                    isMuted = isMuted,
                    onToggleMute = onToggleMute,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    modifier = Modifier.fillMaxSize(),
                    // Restrict play/pause to the centred IconButton and
                    // suppress native player controls so horizontal swipes
                    // reach the carousel pager cleanly.
                    tapMode = MomentVideoTapMode.ButtonOnly,
                    fitToContent = fitToContent,
                )
            } else {
                MomentMediaItem(
                    payload = payload,
                    fileId = fileId,
                    driveId = driveId,
                    keyHeader = keyHeader,
                    isEncrypted = isEncrypted,
                    previewThumbnail = payload.previewThumbnail?.toEmbeddedThumb()
                        ?: previewThumbnail,
                    modifier = Modifier.fillMaxSize(),
                    stepUpToPayload = pagerState.settledPage == pageIndex,
                    // Fit, as the zoom path draws, so a photo looks the same with zoom on or off.
                    fitBounds = true,
                    shape = RectangleShape,
                    onClick = onMediaClick?.let { handler -> { handler(payload) } },
                    onDoubleTap = onDoubleTap,
                    onLongPress = onMediaLongPress?.let { handler -> { offset -> handler(payload, offset) } },
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    isDownloading = downloadingFiles.contains("${messageId}_${payload.key}"),
                    messageId = messageId,
                    isUploading = isUploading,
                    peer = peer,
                    // Inline pinch-zoom; while shrunk for comments the box is a
                    // short band, so keep the lightweight fit render there.
                    enableZoom = enableZoom && !fitToContent,
                    // Only the centred page may gate the pager — a neighbour
                    // (kept composed by beyondViewportPageCount) can't be
                    // pinched, but ignore its reports defensively.
                    onZoomedChanged = { zoomed ->
                        if (pagerState.currentPage == pageIndex) {
                            zoomedPageActive = zoomed
                        }
                    },
                )
            }
        }

        if (hovered && !zoomedPageActive && supportsHoverActions()) {
            if (pagerState.currentPage > 0) {
                PageArrow(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(MR.string.media_carousel_previous),
                    modifier = Modifier.align(Alignment.CenterStart),
                    onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.targetPage - 1) } },
                )
            }
            if (pagerState.currentPage < payloads.lastIndex) {
                PageArrow(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(MR.string.media_carousel_next),
                    modifier = Modifier.align(Alignment.CenterEnd),
                    onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.targetPage + 1) } },
                )
            }
        }

        // Dot indicators — translucent capsule overlay at bottom-center, like
        // Instagram. Drawn over the media so the dots track the same vertical
        // rhythm whether the page is portrait, landscape, or square.
        if (payloads.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(DotSpacing),
            ) {
                repeat(payloads.size) { i ->
                    val active = i == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .size(DotSize)
                            .clip(CircleShape)
                            .background(
                                if (active) Color.White
                                else Color.White.copy(alpha = 0.45f),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun PageArrow(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier.padding(horizontal = 8.dp)) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}
