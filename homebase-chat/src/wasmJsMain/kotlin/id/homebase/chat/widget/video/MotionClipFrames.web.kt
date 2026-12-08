@file:OptIn(InternalSkikoApi::class)

package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import id.homebase.api.browser.guardJsCallback
import kotlinx.coroutines.await
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.wasm.awaitSkiko

/**
 * Plays [url] once, muted, through a `<video>` that is never in the page: each decoded frame is
 * scaled and cropped to this box's pixel size and painted by Compose, so the clip fades, sits under
 * menus, follows the pager and lets touches through like any composable.
 *
 * [onFirstFrame] fires once the first frame is ready to paint; [onEnded] and [onError] (the
 * element's `error` event or a refused `play()`) fire at most once between them.
 */
@Composable
fun MotionClipFrames(
    url: String,
    modifier: Modifier,
    onFirstFrame: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    val target = remember(url) { ClipFrameTarget() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val firstFrame by rememberUpdatedState(onFirstFrame)
    val ended by rememberUpdatedState(onEnded)
    val failed by rememberUpdatedState(onError)

    DisposableEffect(target) {
        var finished = false
        fun finish(report: () -> Unit) {
            if (!finished) {
                finished = true
                report()
            }
        }
        target.decoder = createClipDecoder(
            url,
            onFrame = { guardJsCallback("motionClip.frame") { if (target.onFrame() == 1) firstFrame() } },
            onEnded = { guardJsCallback("motionClip.ended") { finish(ended) } },
            onError = { guardJsCallback("motionClip.error") { finish(failed) } },
        )
        onDispose {
            target.decoder?.let(::disposeClipDecoder)
            target.close()
        }
    }

    LaunchedEffect(target, size) {
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        target.resize(awaitSkiko.await(), size)
    }

    Box(
        modifier
            .onSizeChanged { size = it }
            .drawBehind {
                if (target.frame == 0) return@drawBehind
                val image = target.image ?: return@drawBehind
                drawImage(image, dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
            },
    )
}

private class ClipFrameTarget {
    var decoder: JsAny? = null
    var frame by mutableIntStateOf(0)
        private set
    var image: ImageBitmap? = null
        private set
    private var bitmap: Bitmap? = null

    fun onFrame(): Int {
        bitmap?.notifyPixelsChanged()
        return ++frame
    }

    fun resize(skiko: JsAny, size: IntSize) {
        val decoder = decoder ?: return
        val next = Bitmap()
        if (!next.allocPixels(ImageInfo(size.width, size.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE))) {
            next.close()
            return
        }
        val pixmap = next.peekPixels() ?: return next.close()
        val address = pixmap.addr
        pixmap.close()
        val old = bitmap
        bitmap = next
        image = next.asComposeImageBitmap()
        // The decoder writes on its own schedule: it must point at the new pixels before the old ones are freed.
        setClipTarget(decoder, skiko, address, size.width, size.height)
        old?.close()
    }

    fun close() {
        decoder = null
        image = null
        bitmap?.close()
        bitmap = null
    }
}

// Skiko's linear memory is a separate wasm module's; its buffer is re-read every frame because growth detaches it.
private fun createClipDecoder(url: String, onFrame: () -> Unit, onEnded: () -> Unit, onError: () -> Unit): JsAny = js(
    """{
        var v = document.createElement('video');
        v.muted = true;
        v.playsInline = true;
        v.preload = 'auto';
        var canvas = new OffscreenCanvas(1, 1);
        var ctx = canvas.getContext('2d', { willReadFrequently: !!(window.__motionClipBench && window.__motionClipBench.willReadFrequently) });
        var s = { v: v, canvas: canvas, ctx: ctx, skiko: null, addr: 0, w: 0, h: 0, done: false, rvfc: !!v.requestVideoFrameCallback, handle: 0, last: -1 };
        var bench = window.__motionClipBench;
        if (bench) { bench.copies = 0; bench.copyMs = []; bench.presented = 0; bench.rvfc = s.rvfc; }
        s.copy = function () {
            if (s.done || !s.skiko || !s.w || v.readyState < 2 || !v.videoWidth) return;
            var t0 = performance.now();
            var vw = v.videoWidth, vh = v.videoHeight;
            var k = Math.max(s.w / vw, s.h / vh), sw = s.w / k, sh = s.h / k;
            ctx.drawImage(v, (vw - sw) / 2, (vh - sh) / 2, sw, sh, 0, 0, s.w, s.h);
            var px = ctx.getImageData(0, 0, s.w, s.h).data;
            new Uint8Array(s.skiko.wasmExports.memory.buffer, s.addr, px.length).set(px);
            if (bench) { bench.copies++; bench.copyMs.push(performance.now() - t0); }
            onFrame();
        };
        var tick = function (now, meta) {
            if (s.done) return;
            if (s.rvfc) {
                if (bench && meta) bench.presented = meta.presentedFrames;
                s.copy();
                s.handle = v.requestVideoFrameCallback(tick);
            } else {
                if (v.currentTime !== s.last) { s.last = v.currentTime; s.copy(); }
                s.handle = requestAnimationFrame(tick);
            }
        };
        s.handle = s.rvfc ? v.requestVideoFrameCallback(tick) : requestAnimationFrame(tick);
        v.addEventListener('ended', function () {
            if (s.done) return;
            if (bench) { var q = v.getVideoPlaybackQuality ? v.getVideoPlaybackQuality() : null; bench.decoded = q ? q.totalVideoFrames : -1; bench.dropped = q ? q.droppedVideoFrames : -1; bench.duration = v.duration; bench.videoSize = v.videoWidth + 'x' + v.videoHeight; bench.target = s.w + 'x' + s.h; bench.ended = true; }
            onEnded();
        });
        v.addEventListener('error', function () { if (!s.done) onError(); });
        v.src = url;
        var p = v.play();
        if (p && typeof p.catch === 'function') p.catch(function () { if (!s.done) onError(); });
        return s;
    }"""
)

private fun setClipTarget(decoder: JsAny, skiko: JsAny, address: Int, width: Int, height: Int): Unit = js(
    """{
        decoder.skiko = skiko;
        decoder.addr = address;
        decoder.w = width;
        decoder.h = height;
        decoder.canvas.width = width;
        decoder.canvas.height = height;
        decoder.copy();
    }"""
)

private fun disposeClipDecoder(decoder: JsAny): Unit = js(
    """{
        decoder.done = true;
        decoder.skiko = null;
        try {
            if (decoder.rvfc) decoder.v.cancelVideoFrameCallback(decoder.handle); else cancelAnimationFrame(decoder.handle);
        } catch (e) {}
        try { decoder.v.pause(); decoder.v.removeAttribute('src'); decoder.v.load(); } catch (e) {}
    }"""
)
