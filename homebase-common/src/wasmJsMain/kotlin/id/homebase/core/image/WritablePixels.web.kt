package id.homebase.core.image

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.coroutines.await
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.webext.installPixelsFromArrayBuffer
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.wasm.awaitSkiko
import org.khronos.webgl.ArrayBuffer

/**
 * An opaque RGBA_8888 bitmap that JavaScript refills, frame after frame. [jsSink] is a JS object whose
 * `pixels()` returns a `Uint8Array` of `width * height * 4` bytes, rows top-down with no padding; after
 * writing it, [commit] makes the bitmap show what was written.
 *
 * When [inPlace], that array is the bitmap's own memory in skiko's wasm heap, so a frame costs one
 * write and no allocation. Otherwise it is a buffer of its own that [commit] copies in with skiko's
 * public `installPixelsFromArrayBuffer`.
 */
class WritablePixels private constructor(val bitmap: Bitmap, val jsSink: JsAny, val inPlace: Boolean) : AutoCloseable {
    val width get() = bitmap.width
    val height get() = bitmap.height
    val image: ImageBitmap = bitmap.asComposeImageBitmap()

    suspend fun commit() {
        if (inPlace) {
            bitmap.notifyPixelsChanged()
        } else {
            bitmap.installPixelsFromArrayBuffer(bitmap.imageInfo, ownBuffer(jsSink), bitmap.rowBytes)
        }
    }

    override fun close() = bitmap.close()

    companion object {
        /** Null when skia can't allocate the pixels. */
        suspend fun create(width: Int, height: Int, allowInPlace: Boolean = true): WritablePixels? {
            val bitmap = Bitmap()
            if (!bitmap.allocPixels(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE))) {
                bitmap.close()
                return null
            }
            val inPlace = if (allowInPlace) heapSink(bitmap) else null
            return WritablePixels(bitmap, inPlace ?: ownSink(width * height * 4), inPlace != null)
        }
    }
}

/**
 * The one place that reaches into skiko's internals: its wasm memory, where the bitmap's pixels are.
 * A probe write must come back through skia, so a skiko that moves or renames that memory falls back.
 */
@OptIn(InternalSkikoApi::class)
private suspend fun heapSink(bitmap: Bitmap): JsAny? {
    val pixmap = bitmap.peekPixels() ?: return null
    val address = pixmap.addr
    pixmap.close()
    val sink = runCatching { heapView(awaitSkiko.await(), address, bitmap.width * bitmap.height * 4) }.getOrNull() ?: return null
    val last = bitmap.width * bitmap.height - 1
    writeProbe(sink, last)
    bitmap.notifyPixelsChanged()
    val landed = bitmap.getColor(0, 0) == PROBE_FIRST && bitmap.getColor(last % bitmap.width, last / bitmap.width) == PROBE_LAST
    return sink.takeIf { landed }
}

private const val PROBE_FIRST = 0xFF123456.toInt()
private const val PROBE_LAST = 0xFF654321.toInt()

// The heap's buffer is replaced whenever the heap grows, which detaches every view of the old one.
private fun heapView(skiko: JsAny, address: Int, length: Int): JsAny? = js(
    """{
        var memory = skiko && skiko.wasmExports && skiko.wasmExports.memory;
        if (!memory || !(memory.buffer instanceof ArrayBuffer) || address <= 0 || address + length > memory.buffer.byteLength) return null;
        var sink = { view: null };
        sink.pixels = function () {
            if (sink.view === null || sink.view.buffer !== memory.buffer) sink.view = new Uint8Array(memory.buffer, address, length);
            return sink.view;
        };
        return sink;
    }"""
)

private fun writeProbe(sink: JsAny, lastPixel: Int): Unit = js(
    """{
        var p = sink.pixels();
        p.set([0x12, 0x34, 0x56, 0xFF], 0);
        p.set([0x65, 0x43, 0x21, 0xFF], lastPixel * 4);
    }"""
)

private fun ownSink(length: Int): JsAny = js("{ var b = new Uint8Array(length); return { pixels: function () { return b; } }; }")

private fun ownBuffer(sink: JsAny): ArrayBuffer = js("sink.pixels().buffer")
