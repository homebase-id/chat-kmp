package id.homebase.core.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.IRect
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

    /** False when skia couldn't take the frame. */
    suspend fun commit(): Boolean {
        if (commitNow()) return true
        // skiko mallocs the copy before it suspends: cancelled there, the copy would never be freed.
        return withContext(NonCancellable) {
            bitmap.installPixelsFromArrayBuffer(bitmap.imageInfo, ownBuffer(jsSink), bitmap.rowBytes)
        }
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
            val inPlace = try {
                if (allowInPlace) heapSink(bitmap) else null
            } catch (e: CancellationException) {
                bitmap.close()
                throw e
            }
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
    val skiko = try {
        awaitSkiko.await<JsAny>()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        return null
    }
    val sink = heapView(skiko, address, bitmap.width * bitmap.height * 4) ?: return null
    return sink.takeIf { seesBitmap(bitmap, it) }
}

// Only reads through the sink: one that misses the bitmap points at someone else's memory.
internal fun seesBitmap(bitmap: Bitmap, sink: JsAny): Boolean {
    bitmap.erase(PROBE_FIRST)
    bitmap.erase(PROBE_LAST, IRect.makeXYWH(bitmap.width - 1, bitmap.height - 1, 1, 1))
    return readsProbe(sink, bitmap.width * bitmap.height - 1)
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

private fun readsProbe(sink: JsAny, lastPixel: Int): Boolean = js(
    """{
        var p = sink.pixels(), i = lastPixel * 4;
        return p[0] === 0x12 && p[1] === 0x34 && p[2] === 0x56 && p[3] === 0xFF
            && p[i] === 0x65 && p[i + 1] === 0x43 && p[i + 2] === 0x21 && p[i + 3] === 0xFF;
    }"""
)

private fun ownSink(length: Int): JsAny = js("{ var b = new Uint8Array(length); return { pixels: function () { return b; } }; }")

private fun ownBuffer(sink: JsAny): ArrayBuffer = js("sink.pixels().buffer")
