package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import id.homebase.api.browser.guardJsCallback
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.util.toBlobObjectUrl
import id.homebase.api.video.VideoContent
import id.homebase.api.video.VideoPlayerData
import id.homebase.api.video.resolveVideoContent
import id.homebase.api.video.videoAccess
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.util.showHtmlOverlay
import id.homebase.resources.MR
import id.homebase.resources.video_web_large_playback_unsupported
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private sealed interface WebVps {
    data object Loading : WebVps
    data object Mp4Playing : WebVps
    data object HlsUnsupported : WebVps
    data class Error(val failure: VideoFailure) : WebVps
}

/**
 * Web video playback: decrypt the (already warm-cached) payload and play it through a real HTML
 * `<video>` overlaid on the Compose canvas (see [createVideoOverlay]). MP4/compress-path clips
 * play; >5 MB HLS clips show a "not yet" message rather than a dark, stuck player (deferred —
 * `VideoCompressionService.remuxTsToMp4` exists for a future follow-up).
 */
@Composable
actual fun VideoPlayerSurface(
    data: FullScreenOverlay.VideoPlayerData,
    modifier: Modifier,
    onProgress: (Float) -> Unit,
    muted: Boolean,
    useNativeControls: Boolean,
    @Suppress("UNUSED_PARAMETER") useInlineOptimizations: Boolean,
    @Suppress("UNUSED_PARAMETER") startPositionMs: Long,
    @Suppress("UNUSED_PARAMETER") onPositionUpdate: (Long) -> Unit,
    onFirstFrame: () -> Unit,
    useZoomFill: Boolean,
    onEnded: () -> Unit,
    replayToken: Int,
    // Press-and-hold pause is driven from the compact-timeline inline tile;
    // web playback is partial, so the flag is accepted to satisfy the expect
    // signature but not wired here.
    @Suppress("UNUSED_PARAMETER") paused: Boolean,
    onError: (VideoFailure) -> Unit,
    onRetry: (() -> Unit)?,
    // The browser's own controls stand in for the caller's on web (see VideoPlayback).
    @Suppress("UNUSED_PARAMETER") playback: VideoPlayback?,
    alpha: () -> Float,
) {
    val payloadReader = koinInject<PayloadReader>()
    val density = LocalDensity.current.density
    // ponytail: no explicit Screen Wake Lock on web. An actively-playing DOM
    // <video> already inhibits sleep on the browsers that matter, and the Wake
    // Lock API would need extra JS interop + permission handling for negligible
    // gain. No-op by design.

    var state by remember(data) { mutableStateOf<WebVps>(WebVps.Loading) }
    var element by remember(data) { mutableStateOf<JsAny?>(null) }
    var objectUrl by remember(data) { mutableStateOf<String?>(null) }
    var bounds by remember(data) { mutableStateOf<Rect?>(null) }
    var started by remember(data) { mutableStateOf(false) }
    val currentAlpha by rememberUpdatedState(alpha)

    // Resolved in composable scope — stringResource can't run inside the
    // LaunchedEffect below (#959).
    val failures = rememberVideoFailures()
    val hlsUnsupportedError = stringResource(MR.string.video_web_large_playback_unsupported)

    LaunchedEffect(data) {
        onProgress(0f)
        try {
            val videoData = data.toVideoData()
            val content = resolveVideoContent(
                videoData,
                payloadReader.videoAccess(videoData.location),
                // Web builds a Blob object URL, so it needs bytes (the wasm FS
                // is RAM-backed anyway). The render-limit guard bounds it: an
                // oversized MP4 throws PayloadTooLargeException into the catch
                // below → unplayable message instead of OOM-ing the tab (#845).
                preferBytes = true,
                onDownloadProgress = { onProgress(it * 0.9f) },
            )
            when (content) {
                is VideoContent.Mp4File -> error("Mp4File is the file-backed variant — web passes preferBytes")
                is VideoContent.Mp4Bytes -> {
                    val mime = content.metadata.mimeType.ifBlank { "video/mp4" }
                    val url = content.bytes.toBlobObjectUrl(mime)
                    objectUrl = url
                    // Without controls the element takes no touches, so the page under it gets them.
                    val el = createVideoOverlay(muted, controls = useNativeControls)
                    if (useZoomFill || !useNativeControls) setVideoOverlayCover(el)
                    setVideoOverlayOpacity(el, currentAlpha().toDouble())
                    addVideoOverlayFirstFrameListener(el) { guardJsCallback("video.firstFrame") { onFirstFrame() } }
                    addVideoOverlayErrorListener(el) {
                        guardJsCallback("video.error") {
                            // The <video> sits above the canvas and would cover the message.
                            setVideoOverlayHidden(el, true)
                            val failure = failures.of(null)
                            state = WebVps.Error(failure)
                            onError(failure)
                        }
                    }
                    addVideoOverlayProgressListener(el) { _, _ ->
                        guardJsCallback("video.progress") { onProgress(1f) }
                    }
                    addVideoOverlayEndedListener(el) { guardJsCallback("video.ended") { onEnded() } }
                    setVideoOverlaySrc(el, url)
                    // NOTE: do NOT play here — the element has no on-screen bounds yet, so it
                    // would play through invisibly and end before it's ever shown. Play is kicked
                    // off from the bounds effect below, once the element has real (non-zero) bounds.
                    element = el
                    state = WebVps.Mp4Playing
                    onProgress(1f)
                }

                is VideoContent.Hls -> {
                    // >5 MB clips ship as encrypted HLS; a native browser <video> can't play an
                    // .m3u8 blob and we don't remux on web yet. Show a message instead of a dark
                    // stuck player.
                    state = WebVps.HlsUnsupported
                    onError(VideoFailure(hlsUnsupportedError))
                    onProgress(1f)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = failures.of(e)
            state = WebVps.Error(failure)
            onError(failure)
            onProgress(1f)
        }
    }

    LaunchedEffect(element) {
        val el = element ?: return@LaunchedEffect
        snapshotFlow { currentAlpha() }.collect { setVideoOverlayOpacity(el, it.toDouble()) }
    }

    // Keep the DOM <video> aligned with this composable's on-screen bounds — runs once the element
    // exists and again on every layout change. Compose px -> CSS px via density. When the surface
    // is ~full viewport (the full-screen player) with controls, reserve the top app-bar height so its
    // back/menu stay tappable, since the DOM video always paints above the Compose canvas.
    LaunchedEffect(element, bounds) {
        val el = element ?: return@LaunchedEffect
        val b = bounds ?: return@LaunchedEffect
        val leftCss = (b.left / density).toDouble()
        var topCss = (b.top / density).toDouble()
        val widthCss = (b.width / density).toDouble()
        var heightCss = (b.height / density).toDouble()
        if (useNativeControls && heightCss >= viewportHeightPx() * 0.8) {
            val appBarInset = 56.0
            topCss += appBarInset
            heightCss -= appBarInset
        }
        showHtmlOverlay(el, leftCss, topCss, widthCss, heightCss)
        // Autoplay only once the element is actually on screen. Native controls remain as a
        // fallback if the browser blocks the programmatic play() (no recent user gesture).
        if (!started && widthCss > 0.0 && heightCss > 0.0) {
            started = true
            playVideoOverlay(el)
        }
    }

    // Replay-in-place when the host's "Watch again" bumps replayToken. Guard on
    // > 0 so the initial composition doesn't restart before first play.
    LaunchedEffect(element, replayToken) {
        val el = element ?: return@LaunchedEffect
        if (replayToken > 0) replayVideoOverlay(el)
    }

    DisposableEffect(data) {
        onDispose {
            element?.let { removeVideoOverlay(it) }
            objectUrl?.let { revokeObjectUrlJs(it) }
        }
    }

    Box(modifier = modifier.onGloballyPositioned { bounds = it.boundsInWindow() }) {
        when (val s = state) {
            WebVps.Loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            WebVps.Mp4Playing -> Unit // the DOM <video> renders over this Box
            WebVps.HlsUnsupported -> Text(
                text = stringResource(MR.string.video_web_large_playback_unsupported),
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )

            is WebVps.Error -> VideoErrorMessage(s.failure, Modifier.align(Alignment.Center), onRetry)
        }
    }
}

actual val platformVideoControlsStyle: VideoControlsStyle? = null

actual val playsMotionClips: Boolean = true

actual val videoPaintsAbovePage: Boolean = true
