package id.homebase.core.image

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.wasm.awaitSkiko
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WritablePixelsTest {
    @Test
    fun jsWritesLandInTheBitmapInPlace() = runTest {
        assertNotNull(WritablePixels.create(3, 2)).use { pixels ->
            assertTrue(pixels.inPlace, "skiko's heap is no longer reachable: frames fall back to a copy and an allocation each")
            assertShows(pixels, seed = 1)
            assertShows(pixels, seed = 2)
        }
    }

    @OptIn(InternalSkikoApi::class)
    @Test
    fun writesStillLandAfterSkikosHeapGrows() = runTest {
        assertNotNull(WritablePixels.create(3, 2)).use { pixels ->
            assertShows(pixels, seed = 1)
            val skiko = awaitSkiko.await<JsAny>()
            val before = heapBytes(skiko)
            val big = Bitmap()
            try {
                assertTrue(big.allocPixels(ImageInfo(4096, 4096, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)))
                assertTrue(heapBytes(skiko) > before, "the heap didn't grow, so this proves nothing")
                assertShows(pixels, seed = 3)
            } finally {
                big.close()
            }
        }
    }

    @Test
    fun theFallbackShowsTheSameWrites() = runTest {
        assertNotNull(WritablePixels.create(3, 2, allowInPlace = false)).use { pixels ->
            assertFalse(pixels.inPlace)
            assertShows(pixels, seed = 1)
            assertShows(pixels, seed = 2)
        }
    }

    @Test
    fun aCancelledFallbackCommitStillHandsItsCopyToTheBitmap() = runTest {
        assertNotNull(WritablePixels.create(3, 2, allowInPlace = false)).use { pixels ->
            fill(pixels.jsSink, seed = 1)
            val committing = launch(start = CoroutineStart.UNDISPATCHED) { pixels.commit() }
            assertTrue(committing.isActive, "the commit didn't suspend, so this proves nothing")
            committing.cancel()
            committing.join()
            assertEquals(expectedColor(0, seed = 1), pixels.bitmap.getColor(0, 0), "the cancelled commit dropped the copy skiko had allocated")
        }
    }

    @Test
    fun cancellingCreateHandsBackNoPixels() = runTest {
        var created: WritablePixels? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) { created = WritablePixels.create(3, 2) }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertNull(created?.also { it.close() }, "a cancelled create still handed back pixels")
    }

    @Test
    fun aProbeThatMissesTheBitmapWritesNothing() {
        val bitmap = Bitmap()
        try {
            assertTrue(bitmap.allocPixels(ImageInfo(3, 2, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)))
            val elsewhere = patternedSink(3 * 2 * 4)
            assertFalse(seesBitmap(bitmap, elsewhere))
            assertTrue(stillPatterned(elsewhere), "the probe wrote into memory that isn't the bitmap's")
        } finally {
            bitmap.close()
        }
    }

    private suspend fun assertShows(pixels: WritablePixels, seed: Int) {
        fill(pixels.jsSink, seed)
        assertTrue(pixels.commit())
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val i = y * pixels.width + x
            assertEquals(expectedColor(i, seed), pixels.bitmap.getColor(x, y), "pixel ($x, $y) after write $seed")
        }
    }

    private fun expectedColor(pixel: Int, seed: Int) =
        (0xFF shl 24) or (channel(pixel, 0, seed) shl 16) or (channel(pixel, 1, seed) shl 8) or channel(pixel, 2, seed)

    private fun channel(pixel: Int, c: Int, seed: Int) = (pixel * 40 + c * 7 + seed * 13) and 0xFF
}

private fun fill(sink: JsAny, seed: Int): Unit = js(
    """{
        var p = sink.pixels();
        for (var i = 0; i < p.length / 4; i++) {
            for (var c = 0; c < 3; c++) p[i * 4 + c] = (i * 40 + c * 7 + seed * 13) & 0xFF;
            p[i * 4 + 3] = 0xFF;
        }
    }"""
)

private fun patternedSink(length: Int): JsAny =
    js("{ var b = new Uint8Array(length); for (var i = 0; i < length; i++) b[i] = (i * 7 + 1) & 0xFF; return { pixels: function () { return b; } }; }")

private fun stillPatterned(sink: JsAny): Boolean =
    js("{ var b = sink.pixels(); for (var i = 0; i < b.length; i++) if (b[i] !== ((i * 7 + 1) & 0xFF)) return false; return true; }")

private fun heapBytes(skiko: JsAny): Int = js("skiko.wasmExports.memory.buffer.byteLength")

