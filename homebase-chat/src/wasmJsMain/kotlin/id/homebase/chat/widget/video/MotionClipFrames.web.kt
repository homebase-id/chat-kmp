package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import co.touchlab.kermit.Logger
import id.homebase.api.browser.guardJsCallback
import id.homebase.core.image.WritablePixels
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Plays [url] once, muted, through a `<video>` that is never in the page: each decoded frame is cropped
 * to fill this box, scaled to its pixel size (or the clip's, if smaller) and painted by Compose, so the
 * clip fades, sits under menus, follows the pager and lets touches through like any composable.
 *
 * [onFirstFrame] fires once the first frame is in the bitmap being painted; [onEnded] and [onError] (the
 * element's `error` event or a refused `play()`) fire at most once between them.
 */
@Composable
internal fun MotionClipFrames(
    url: String,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    val clip = remember(url) { ClipFrames() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    val firstFrame by rememberUpdatedState(onFirstFrame)
    val ended by rememberUpdatedState(onEnded)
    val failed by rememberUpdatedState(onError)

    DisposableEffect(clip) {
        val decoder = createClipDecoder(
            url,
            onVideoSize = { w, h -> guardJsCallback("motionClip.size") { clip.videoSize = IntSize(w, h) } },
            onFrame = {
                guardJsCallback("motionClip.frame") {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { if (clip.commit()) firstFrame() }
                }
            },
            onEnded = { guardJsCallback("motionClip.ended") { ended() } },
            onError = { reason ->
                guardJsCallback("motionClip.error") {
                    Logger.w { "MotionClipFrames: the clip stopped: $reason" }
                    failed()
                }
            },
        )
        clip.decoder = decoder
        onDispose {
            disposeClipDecoder(decoder)
            clip.close()
        }
    }

    LaunchedEffect(clip, box, clip.videoSize) {
        clip.resize(frameSize(box, clip.videoSize))
    }

    Box(
        modifier
            .onSizeChanged { box = it }
            .drawBehind {
                if (clip.frame == 0) return@drawBehind
                val image = clip.pixels?.image ?: return@drawBehind
                drawImage(image, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
            },
    )
}

/** The box's size, unless the clip's cropped frame is smaller: Compose scales that up for nothing. */
private fun frameSize(box: IntSize, video: IntSize): IntSize {
    if (box.width <= 0 || box.height <= 0 || video.width <= 0 || video.height <= 0) return IntSize.Zero
    val scale = max(box.width.toFloat() / video.width, box.height.toFloat() / video.height)
    if (scale <= 1f) return box
    return IntSize(max(1, (box.width / scale).roundToInt()), max(1, (box.height / scale).roundToInt()))
}

private class ClipFrames {
    var decoder: JsAny? = null
    var videoSize by mutableStateOf(IntSize.Zero)
    var frame by mutableIntStateOf(0)
        private set
    var pixels: WritablePixels? = null
        private set
    // A commit off the in-place path suspends; the pixels it writes mustn't be swapped or freed under it.
    private val lock = Mutex()
    private var closed = false

    /** True for the first frame. A frame that arrives while the last is still being committed is dropped. */
    suspend fun commit(): Boolean {
        if (!lock.tryLock()) return false
        try {
            val target = pixels ?: return false
            target.commit()
            return ++frame == 1
        } finally {
            if (closed) release()
            lock.unlock()
        }
    }

    suspend fun resize(size: IntSize) = lock.withLock {
        val decoder = decoder ?: return@withLock
        if (closed || size == IntSize.Zero || size == pixels?.let { IntSize(it.width, it.height) }) return@withLock
        val next = WritablePixels.create(size.width, size.height) ?: return@withLock
        val old = pixels
        pixels = next
        // The decoder writes on its own schedule: it must point at the new pixels before the old ones are freed.
        setClipTarget(decoder, next.jsSink, size.width, size.height)
        old?.close()
    }

    fun close() {
        closed = true
        decoder = null
        if (!lock.isLocked) release()
    }

    private fun release() {
        pixels?.close()
        pixels = null
    }
}

private fun createClipDecoder(
    url: String,
    onVideoSize: (Int, Int) -> Unit,
    onFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: (String) -> Unit,
): JsAny = js(
    """{
        var v = document.createElement('video');
        v.muted = true;
        v.playsInline = true;
        v.preload = 'auto';
        var s = { v: v, sink: null, w: 0, h: 0, done: false, ctx: null, handle: 0, last: -1 };
        s.rvfc = typeof v.requestVideoFrameCallback === 'function';
        var finish = function (report, reason) { if (!s.done) { s.done = true; report(reason); } };
        var newCanvas = function () { return typeof OffscreenCanvas === 'function' ? new OffscreenCanvas(1, 1) : document.createElement('canvas'); };

        s.copy = function () {
            if (s.done || !s.sink || v.readyState < 2 || !v.videoWidth) return;
            var vw = v.videoWidth, vh = v.videoHeight;
            var k = Math.max(s.w / vw, s.h / vh), sw = s.w / k, sh = s.h / k, sx = (vw - sw) / 2, sy = (vh - sh) / 2;
            try {
                // Not willReadFrequently: that keeps the canvas on the CPU, 2-3x slower a frame in Chrome.
                if (!s.ctx) s.ctx = newCanvas().getContext('2d', { alpha: false });
                var canvas = s.ctx.canvas;
                if (canvas.width !== s.w || canvas.height !== s.h) { canvas.width = s.w; canvas.height = s.h; }
                s.ctx.drawImage(v, sx, sy, sw, sh, 0, 0, s.w, s.h);
                s.sink.pixels().set(s.ctx.getImageData(0, 0, s.w, s.h).data);
            } catch (e) {
                finish(onError, 'drawing a frame failed: ' + e);
                return;
            }
            onFrame();
        };

        var tick = function () {
            if (s.done) return;
            if (s.rvfc) {
                s.copy();
                s.handle = v.requestVideoFrameCallback(tick);
            } else {
                if (v.currentTime !== s.last) { s.last = v.currentTime; s.copy(); }
                s.handle = requestAnimationFrame(tick);
            }
        };
        s.handle = s.rvfc ? v.requestVideoFrameCallback(tick) : requestAnimationFrame(tick);
        var size = function () { if (v.videoWidth) onVideoSize(v.videoWidth, v.videoHeight); };
        v.addEventListener('loadedmetadata', size);
        v.addEventListener('resize', size);
        v.addEventListener('ended', function () { finish(onEnded, ''); });
        v.addEventListener('error', function () { finish(onError, 'media error ' + (v.error ? v.error.code + ' ' + v.error.message : '')); });
        v.src = url;
        v.play().catch(function (e) { finish(onError, 'play() refused: ' + e); });
        return s;
    }"""
)

private fun setClipTarget(decoder: JsAny, sink: JsAny, width: Int, height: Int): Unit = js(
    """{
        decoder.sink = sink;
        decoder.w = width;
        decoder.h = height;
        decoder.copy();
    }"""
)

private fun disposeClipDecoder(decoder: JsAny): Unit = js(
    """{
        decoder.done = true;
        decoder.sink = null;
        if (decoder.rvfc) decoder.v.cancelVideoFrameCallback(decoder.handle); else cancelAnimationFrame(decoder.handle);
        decoder.v.pause();
        decoder.v.removeAttribute('src');
        decoder.v.load();
    }"""
)
