package id.homebase.core.image

import kotlinx.coroutines.await
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.webext.installPixelsFromArrayBuffer
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.wasm.awaitSkiko
import org.khronos.webgl.ArrayBuffer

/** An opaque RGBA_8888 bitmap whose [jsSink]'s `pixels()` is a top-down, unpadded `Uint8Array` JavaScript writes frames into. */
class WritablePixels private constructor(val bitmap: Bitmap, val jsSink: JsAny, val inPlace: Boolean) : AutoCloseable {
    val width get() = bitmap.width
    val height get() = bitmap.height

    /** Makes the bitmap show what was written, if that needs no suspending; otherwise false, and [commit] must. */
    fun commitNow(): Boolean {
        if (inPlace) bitmap.notifyPixelsChanged()
        return inPlace
    }

    suspend fun commit() {
        if (!commitNow()) bitmap.installPixelsFromArrayBuffer(bitmap.imageInfo, ownBuffer(jsSink), bitmap.rowBytes)
    }

    override fun close() = bitmap.close()

    companion object {
        /** Null when skia can't allocate the pixels. */
        suspend fun create(width: Int, height: Int): WritablePixels? = create(width, height, allowInPlace = true)

        internal suspend fun create(width: Int, height: Int, allowInPlace: Boolean): WritablePixels? {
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

// A view into skiko's wasm memory, where the bitmap's pixels live; the probe makes a skiko that moves it fall back to a copy.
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
