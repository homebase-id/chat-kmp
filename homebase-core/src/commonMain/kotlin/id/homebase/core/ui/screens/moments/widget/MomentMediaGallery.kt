package id.homebase.core.ui.screens.moments.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.client.payload.PeerFileRef
import kotlin.uuid.Uuid

// Sizing is aspect-ratio driven so the gallery fills the parent's width, unlike the chat version which clamps
// to a fixed bubble size. 2+ payloads become an Instagram-style carousel.
// Default `shape` is RectangleShape — the parent is expected to clip its own outer corners.
@Composable
fun MomentMediaGallery(
    payloads: List<PayloadDescriptor>,
    fileId: Uuid,
    driveId: Uuid,
    previewThumbnail: EmbeddedThumb? = null,
    keyHeader: KeyHeader,
    isEncrypted: Boolean,
    modifier: Modifier = Modifier,
    onMediaClick: ((PayloadDescriptor) -> Unit)? = null,
    onMediaLongPress: ((PayloadDescriptor, Offset) -> Unit)? = null,
    shape: Shape = RectangleShape,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    messageId: Uuid,
    downloadingFiles: Set<String>,
    isUploading: Boolean = false,
    // Shared across all videos in the feed (one tap persists).
    isMuted: Boolean = true,
    onToggleMute: () -> Unit = {},
    onDoubleTap: (() -> Unit)? = null,
    // Ignored by SingleImageLayout — single videos autoplay via the parent setting playingMomentId.
    autoplayActive: Boolean = false,
    // No-op on the single-payload path.
    onVisiblePayloadChanged: (String) -> Unit = {},
    // Carousel only: replaces the video pages' own play/pause toggle (the host owns playback).
    onVideoTap: ((PayloadDescriptor) -> Unit)? = null,
    // Set while the host card is shrunk for the comments sheet.
    fitToContent: Boolean = false,
    // Null = Moments. The feed passes FeedMinMediaAspect: very tall portraits are clamped, the carousel takes the first
    // item's frame in black, and photos get no inline zoom.
    minAspect: Float? = null,
    // A followed post's media is read from the author's drive; no default, so no caller can drop it.
    peer: PeerFileRef?,
    // Feed timeline only: a single photo fills its cell, cropped past [minAspect] or the height cap.
    cropToCell: Boolean = false,
) {
    if (payloads.isEmpty()) return

    Box(modifier = modifier.fillMaxWidth().clip(shape)) {
        if (payloads.size == 1) {
            SingleImageLayout(
                payload = payloads[0],
                fileId = fileId,
                driveId = driveId,
                keyHeader = keyHeader,
                isEncrypted = isEncrypted,
                previewThumbnail = previewThumbnail
                    ?: payloads[0].previewThumbnail?.toEmbeddedThumb(),
                onMediaClick = onMediaClick,
                onMediaLongPress = onMediaLongPress,
                onDoubleTap = onDoubleTap,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                messageId = messageId,
                downloadingFiles = downloadingFiles,
                isUploading = isUploading,
                fitToContent = fitToContent,
                minAspect = minAspect,
                peer = peer,
                cropToCell = cropToCell,
            )
        } else {
            MomentMediaCarousel(
                payloads = payloads,
                fileId = fileId,
                driveId = driveId,
                previewThumbnail = previewThumbnail,
                keyHeader = keyHeader,
                isEncrypted = isEncrypted,
                messageId = messageId,
                downloadingFiles = downloadingFiles,
                isUploading = isUploading,
                isMuted = isMuted,
                onToggleMute = onToggleMute,
                onMediaClick = onMediaClick,
                onMediaLongPress = onMediaLongPress,
                onDoubleTap = onDoubleTap,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                autoplayActive = autoplayActive,
                onVisiblePayloadChanged = onVisiblePayloadChanged,
                onVideoTap = onVideoTap,
                fitToContent = fitToContent,
                minAspect = minAspect,
                peer = peer,
            )
        }
    }
}

@Composable
private fun SingleImageLayout(
    payload: PayloadDescriptor,
    fileId: Uuid,
    driveId: Uuid,
    keyHeader: KeyHeader,
    isEncrypted: Boolean,
    previewThumbnail: EmbeddedThumb?,
    onMediaClick: ((PayloadDescriptor) -> Unit)?,
    onMediaLongPress: ((PayloadDescriptor, Offset) -> Unit)?,
    onDoubleTap: (() -> Unit)?,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    messageId: Uuid,
    downloadingFiles: Set<String>,
    isUploading: Boolean,
    fitToContent: Boolean = false,
    minAspect: Float? = null,
    peer: PeerFileRef?,
    cropToCell: Boolean,
) {
    // Computed from thumbnail metadata so the cell sizes before the (possibly remote, encrypted) full image is
    // decoded. The photo is drawn ContentScale.Fit unless [cropToCell], so the cell must match the photo's real
    // aspect or Fit leaves blank bars. Only extreme panoramas are clamped to [MaxFeedPhotoAspect]; a non-null
    // [minAspect] (feed only) also floors very tall portraits.
    val aspect = (aspectRatioFor(payload) ?: 1f)
        .coerceAtMost(MaxFeedPhotoAspect)
        .let { if (minAspect != null) it.coerceAtLeast(minAspect) else it }

    // TEMPORARY: a portrait photo renders correctly and then re-crops. Keyed on `aspect`, so a second line for
    // one payload is the bug reproducing.
    LaunchedEffect(payload.key, aspect) {
        val preview = payload.previewThumbnail
        val largest = payload.thumbnails?.lastOrNull()
        Logger.i(tag = "MomentAspect") {
            "key=${payload.key} aspect=$aspect " +
                "preview=${preview?.pixelWidth}x${preview?.pixelHeight} " +
                "largestThumb=${largest?.pixelWidth}x${largest?.pixelHeight} " +
                "thumbCount=${payload.thumbnails?.size ?: 0} " +
                "source=${if (preview != null) "preview" else if (largest != null) "thumbnail" else "FALLBACK_1:1"}"
        }
    }

    // Feed only (minAspect != null): cap the photo's height so a tall post fits a screenful, drawn Fit and
    // scaled down rather than cropped unless [cropToCell]. Moments keeps the natural-aspect height.
    val maxMediaHeight = if (minAspect != null) feedMediaMaxHeight() else Dp.Unspecified

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cellModifier = if (fitToContent) {
            Modifier.fillMaxSize()
        } else {
            val naturalHeight = maxWidth / aspect
            val cellHeight =
                if (maxMediaHeight != Dp.Unspecified) minOf(naturalHeight, maxMediaHeight)
                else naturalHeight
            Modifier.fillMaxWidth().height(cellHeight)
        }

        MomentMediaItem(
            payload = payload,
            fileId = fileId,
            driveId = driveId,
            keyHeader = keyHeader,
            isEncrypted = isEncrypted,
            previewThumbnail = previewThumbnail,
            modifier = cellModifier,
            // fitBounds routes MomentMediaItem to ContentScale.Fit and makes it honour [cellModifier] instead of
            // re-imposing the image's intrinsic aspect ratio.
            preserveAspectRatio = fitToContent,
            fitBounds = fitToContent || (minAspect != null && !cropToCell),
            shape = RectangleShape,
            // Keep the nullability: wrapping a nullable handler in a non-null lambda made the item ALWAYS
            // register a pointer detector that silently consumed taps, breaking the card-level multi-tap one.
            onClick = onMediaClick?.let { handler -> { handler(payload) } },
            onDoubleTap = onDoubleTap,
            onLongPress = onMediaLongPress?.let { handler -> { offset -> handler(payload, offset) } },
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            isDownloading = downloadingFiles.contains("${messageId}_${payload.key}"),
            messageId = messageId,
            isUploading = isUploading,
            peer = peer,
            // Feed uses the non-zoom Fit path (loads a thumbnail, not the full payload); Moments keeps pinch-zoom.
            enableZoom = minAspect == null,
        )
    }
}

// Crop cap for the single-VIDEO feed tile. 0.8 == a 4:5 portrait frame, center-cropped so it reads as a card
// instead of a short strip; taller portrait videos keep their natural height. Photos use [MaxFeedPhotoAspect].
internal const val MaxFeedMediaAspect = 0.8f

// Upper bound on a single-PHOTO feed cell's aspect. 1.91 ≈ Instagram's widest landscape. The photo is drawn
// Fit, so the cell tracks its real aspect and Fit fills it exactly; only wider panoramas letterbox slightly
// (the timeline crops them).
internal const val MaxFeedPhotoAspect = 1.91f

// Feed only: a single photo's or link preview image's height is capped to this fraction of the window so a tall
// post fits a screenful. 0.7 leaves room for the header/caption/actions. Tune here.
private const val FeedMediaMaxScreenFraction = 0.7f

@Composable
internal fun feedMediaMaxHeight(screenFraction: Float = FeedMediaMaxScreenFraction): Dp =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * screenFraction

internal fun aspectRatioFor(payload: PayloadDescriptor): Float? {
    val thumb = payload.previewThumbnail ?: payload.thumbnails?.lastOrNull()
    val w = thumb?.pixelWidth
    val h = thumb?.pixelHeight
    if (w == null || h == null || w <= 0 || h <= 0) return null
    return w.toFloat() / h.toFloat()
}
