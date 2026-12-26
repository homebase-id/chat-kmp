package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.util.toBlobObjectUrl
import id.homebase.api.video.VideoContent
import id.homebase.api.video.resolveVideoContent
import id.homebase.api.video.videoAccess
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.ui.OverPage

/*
 * DOM bridge for web video playback.
 *
 * Compose/wasmJs renders into a <canvas>, so a real HTML5 <video> has to be a separate DOM element
 * positioned over the composable's on-screen bounds. We append it to `document.body` with
 * `position: fixed` (NOT inside `#ComposeApp` — that element is owned by `ComposeViewport`, and a
 * child appended there is not laid out: it reports `offsetParent: null` / `0x0`). Compose's
 * `boundsInWindow()` is relative to `#ComposeApp`, so `showHtmlOverlay` adds `#ComposeApp`'s
 * viewport offset (the safe-area inset; zero on desktop) to convert to fixed/viewport coordinates.
 * A high z-index keeps it above the canvas; native `controls` give play/seek/volume for free.
 */

/**
 * Create a hidden fixed-position <video> appended to <body>; returns the handle. [controls] toggles
 * the browser's native control bar — on for plain playback, off for the trim surface (which draws
 * its own scrubber).
 */
internal fun createVideoOverlay(muted: Boolean, controls: Boolean): JsAny = js(
    """{
        var v = document.createElement('video');
        v.setAttribute('playsinline', '');
        v.controls = controls;
        v.muted = muted;
        v.style.position = 'fixed';
        v.style.objectFit = 'contain';
        v.style.background = 'black';
        v.style.zIndex = '2147483000';
        v.style.display = 'none';
        if (!controls) v.style.pointerEvents = 'none';
        document.body.appendChild(v);
        return v;
    }"""
)

/** Hides the element without changing layout, so the canvas (poster, play button) underneath shows through. */
internal fun setVideoOverlayHidden(el: JsAny, hidden: Boolean): Unit = js(
    "{ el.style.visibility = hidden ? 'hidden' : 'visible'; }"
)

internal fun setVideoOverlaySrc(el: JsAny, url: String): Unit = js(
    "{ el.src = url; el.load(); }"
)

internal fun playVideoOverlay(el: JsAny): Unit = js(
    "{ var p = el.play(); if (p && typeof p.catch === 'function') p.catch(function () {}); }"
)

/** Lets what's [OverPage] be seen. Apart from [setVideoOverlayHidden], so neither undoes the other. */
@Composable
internal fun MakeWay(el: JsAny?) {
    if (el != null) LaunchedEffect(el, OverPage.isOpen) { setVideoOverlaySeeThrough(el, OverPage.isOpen) }
}

private fun setVideoOverlaySeeThrough(el: JsAny, seeThrough: Boolean): Unit = js(
    "{ el.style.opacity = seeThrough ? '0' : ''; el.style.pointerEvents = seeThrough || !el.controls ? 'none' : ''; }"
)

/** The default rate too: loading a source resets the rate to it. The browser keeps the pitch. */
internal fun setVideoOverlaySpeed(el: JsAny, speed: Float): Unit = js(
    "{ el.defaultPlaybackRate = speed; el.playbackRate = speed; }"
)

internal fun pauseVideoOverlay(el: JsAny): Unit = js(
    "{ try { el.pause(); } catch (e) {} }"
)

/** Seek to [seconds]. Wrapped in try/catch — assigning currentTime before metadata can throw. */
internal fun setVideoOverlayCurrentTime(el: JsAny, seconds: Double): Unit = js(
    "{ try { el.currentTime = seconds; } catch (e) {} }"
)

/** Fire [cb] once the element's first frame is decoded (safe point to seek to a clip start). */
internal fun addVideoOverlayLoadedListener(el: JsAny, cb: () -> Unit): Unit = js(
    "{ el.addEventListener('loadeddata', function () { cb(); }); }"
)

/** Fire [cb] when the element fails to load or decode its source. */
internal fun addVideoOverlayErrorListener(el: JsAny, cb: () -> Unit): Unit = js(
    "{ el.addEventListener('error', function () { cb(); }); }"
)

/** Notify [cb] with (currentTimeSec, durationSec) on data-ready / playing / timeupdate. */
internal fun addVideoOverlayProgressListener(el: JsAny, cb: (Double, Double) -> Unit): Unit = js(
    """{
        var emit = function () { cb(el.currentTime || 0, el.duration || 0); };
        el.addEventListener('loadeddata', emit);
        el.addEventListener('playing', emit);
        el.addEventListener('timeupdate', emit);
    }"""
)

/** Notify [cb] once the <video> reaches the end of the clip (drives "Watch again"). */
internal fun addVideoOverlayEndedListener(el: JsAny, cb: () -> Unit): Unit = js(
    "{ el.addEventListener('ended', function () { cb(); }); }"
)

/** Seek back to the start and resume playback (the "Watch again" action). */
internal fun replayVideoOverlay(el: JsAny): Unit = js(
    """{
        try { el.currentTime = 0; } catch (e) {}
        var p = el.play(); if (p && typeof p.catch === 'function') p.catch(function () {});
    }"""
)

/** Pause, detach the source (so the blob can be revoked) and remove the element from the DOM. */
internal fun removeVideoOverlay(el: JsAny): Unit = js(
    """{
        try { el.pause(); } catch (e) {}
        try { el.removeAttribute('src'); el.load(); } catch (e) {}
        if (el.parentNode) el.parentNode.removeChild(el);
    }"""
)

internal fun viewportHeightPx(): Double = js("window.innerHeight")

internal fun revokeObjectUrlJs(url: String): Unit = js("{ URL.revokeObjectURL(url); }")

/**
 * The video's MP4 as a blob URL for the caller to revoke, or null when it is HLS, which a `<video>` can't play
 * from a blob. An MP4 over the render limit throws `PayloadTooLargeException` rather than OOM the tab.
 */
internal suspend fun PayloadReader.mp4BlobUrl(
    data: FullScreenOverlay.VideoPlayerData,
    onDownloadProgress: ((Float) -> Unit)? = null,
): String? {
    val videoData = data.toVideoData()
    return when (val content = resolveVideoContent(videoData, videoAccess(videoData.location), preferBytes = true, onDownloadProgress = onDownloadProgress)) {
        is VideoContent.Mp4Bytes -> content.bytes.toBlobObjectUrl(content.metadata.mimeType.ifBlank { "video/mp4" })
        is VideoContent.Hls -> null
        is VideoContent.Mp4File -> error("Mp4File is the file-backed variant — web passes preferBytes")
    }
}
