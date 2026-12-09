package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import co.touchlab.kermit.Logger
import id.homebase.api.browser.guardJsCallback
import id.homebase.core.image.WritablePixels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import kotlin.math.max
import kotlin.math.roundToInt

/** Decodes through a `<video>` kept out of the page, since one in the page sits above the canvas, over menus and touches. */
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
            onFrame = { guardJsCallback("motionClip.frame") { clip.onFrame(scope) { firstFrame() } } },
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
            .graphicsLayer()
            .drawBehind {
                val image = clip.image ?: return@drawBehind
                val source = Rect.makeWH(image.width.toFloat(), image.height.toFloat())
                drawIntoCanvas { it.nativeCanvas.drawImageRect(image, source, Rect.makeWH(size.width, size.height), LINEAR, null, true) }
            },
    )
}

private val LINEAR = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)

/** The box's size, unless the clip's cropped frame is smaller: Compose scales that up for nothing. */
private fun frameSize(box: IntSize, video: IntSize): IntSize {
    if (box.width <= 0 || box.height <= 0 || video.width <= 0 || video.height <= 0) return IntSize.Zero
    val scale = max(box.width.toFloat() / video.width, box.height.toFloat() / video.height)
    if (scale <= 1f) return box
    return IntSize(max(1, (box.width / scale).roundToInt()), max(1, (box.height / scale).roundToInt()))
}

internal class ClipFrames {
    var decoder: JsAny? = null
    var videoSize by mutableStateOf(IntSize.Zero)
    var image by mutableStateOf<Image?>(null)
        private set
    private var pixels: WritablePixels? = null
    // A commit off the in-place path suspends; the pixels it writes mustn't be swapped or freed under it.
    private val lock = Mutex()
    private var closed = false

    /** Shows the frame just written; one that arrives while the last is still being committed is dropped. */
    fun onFrame(scope: CoroutineScope, onFirst: () -> Unit) {
        val target = pixels ?: return
        if (closed) return
        if (target.commitNow()) return show(target, onFirst)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!lock.tryLock()) return@launch
            try {
                val current = pixels ?: return@launch
                if (!current.commit()) return@launch fail("skia couldn't take a frame")
                if (!closed) show(current, onFirst)
            } finally {
                if (closed) release()
                lock.unlock()
            }
        }
    }

    private fun show(pixels: WritablePixels, onFirst: () -> Unit) {
        val previous = image
        image = Image.makeFromBitmap(pixels.bitmap)
        previous?.close()
        if (previous == null) onFirst()
    }

    suspend fun resize(size: IntSize) {
        val retargeted = lock.withLock {
            try {
                retarget(size)
            } finally {
                if (closed) release()
            }
        }
        // Copied once the lock is free: onFrame drops a fallback frame while the lock is held.
        if (retargeted) decoder?.let(::copyClipFrame)
    }

    private suspend fun retarget(size: IntSize): Boolean {
        if (decoder == null || size == IntSize.Zero || size == pixels?.let { IntSize(it.width, it.height) }) return false
        val next = WritablePixels.create(size.width, size.height)
        if (next == null) {
            if (pixels == null) fail("no memory for ${size.width}x${size.height} pixels")
            return false
        }
        // close() may have run while create suspended.
        val decoder = decoder ?: return false.also { next.close() }
        val old = pixels
        pixels = next
        // The decoder writes on its own schedule: it must point at the new pixels before the old ones are freed.
        setClipTarget(decoder, next.jsSink, size.width, size.height)
        old?.close()
        return true
    }

    private fun fail(reason: String) {
        decoder?.let { failClip(it, reason) }
    }

    fun close() {
        closed = true
        decoder = null
        if (!lock.isLocked) release()
    }

    private fun release() {
        pixels?.close()
        pixels = null
        image?.close()
        image = null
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
        var s = { v: v, sink: null, w: 0, h: 0, done: false, ctx: null, handle: 0 };
        var finish = function (report, reason) { if (!s.done) { s.done = true; report(reason); } };
        s.fail = function (reason) { finish(onError, reason); };
        // Started by the first target: frames played before there is one are lost.
        s.start = function () {
            if (s.started || s.done) return;
            s.started = true;
            v.play().catch(function (e) { finish(onError, 'play() refused: ' + e); });
        };

        s.copy = function () {
            if (s.done || !s.sink || v.readyState < 2 || !v.videoWidth) return;
            var vw = v.videoWidth, vh = v.videoHeight;
            var k = Math.max(s.w / vw, s.h / vh), sw = s.w / k, sh = s.h / k, sx = (vw - sw) / 2, sy = (vh - sh) / 2;
            try {
                // Not willReadFrequently: that keeps the canvas on the CPU, 2-3x slower a frame in Chrome.
                if (!s.ctx) s.ctx = new OffscreenCanvas(1, 1).getContext('2d', { alpha: false });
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

        if (typeof v.requestVideoFrameCallback !== 'function') { finish(onError, 'no requestVideoFrameCallback'); return s; }
        var tick = function () {
            if (s.done) return;
            s.copy();
            s.handle = v.requestVideoFrameCallback(tick);
        };
        s.handle = v.requestVideoFrameCallback(tick);
        var size = function () { if (v.videoWidth) onVideoSize(v.videoWidth, v.videoHeight); };
        v.addEventListener('loadedmetadata', size);
        v.addEventListener('resize', size);
        v.addEventListener('ended', function () { finish(onEnded, ''); });
        // WebKit can pause a video that isn't in the page, and then sends neither ended nor error.
        v.addEventListener('pause', function () { if (!v.ended) finish(onError, 'paused by the browser'); });
        v.addEventListener('error', function () { finish(onError, 'media error ' + (v.error ? v.error.code + ' ' + v.error.message : '')); });
        v.src = url;
        return s;
    }"""
)

private fun setClipTarget(decoder: JsAny, sink: JsAny, width: Int, height: Int): Unit = js(
    """{
        decoder.sink = sink;
        decoder.w = width;
        decoder.h = height;
        decoder.start();
    }"""
)

private fun copyClipFrame(decoder: JsAny): Unit = js("decoder.copy()")

private fun failClip(decoder: JsAny, reason: String): Unit = js("decoder.fail(reason)")

private fun disposeClipDecoder(decoder: JsAny): Unit = js(
    """{
        decoder.done = true;
        decoder.sink = null;
        if (decoder.handle) decoder.v.cancelVideoFrameCallback(decoder.handle);
        if (decoder.ctx) { decoder.ctx.canvas.width = 0; decoder.ctx.canvas.height = 0; decoder.ctx = null; }
        decoder.v.pause();
        decoder.v.removeAttribute('src');
        decoder.v.load();
    }"""
)
