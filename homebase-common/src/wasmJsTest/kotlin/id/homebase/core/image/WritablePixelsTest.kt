package id.homebase.core.image

import kotlinx.coroutines.await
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
import kotlin.test.assertTrue

class WritablePixelsTest {
    @Test
    fun jsWritesLandInTheBitmapInPlace() = runTest {
        val pixels = assertNotNull(WritablePixels.create(3, 2))
        try {
            assertTrue(pixels.inPlace, "skiko's heap is no longer reachable: frames fall back to a copy and an allocation each")
            assertShows(pixels, seed = 1)
            assertShows(pixels, seed = 2)
        } finally {
            pixels.close()
        }
    }

    @OptIn(InternalSkikoApi::class)
    @Test
    fun writesStillLandAfterSkikosHeapGrows() = runTest {
        val pixels = assertNotNull(WritablePixels.create(3, 2))
        try {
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
        } finally {
            pixels.close()
        }
    }

    @Test
    fun theFallbackShowsTheSameWrites() = runTest {
        val pixels = assertNotNull(WritablePixels.create(3, 2, allowInPlace = false))
        try {
            assertFalse(pixels.inPlace)
            assertShows(pixels, seed = 1)
            assertShows(pixels, seed = 2)
        } finally {
            pixels.close()
        }
    }

    private suspend fun assertShows(pixels: WritablePixels, seed: Int) {
        fill(pixels.jsSink, seed)
        pixels.commit()
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val i = y * pixels.width + x
            val expected = (0xFF shl 24) or (channel(i, 0, seed) shl 16) or (channel(i, 1, seed) shl 8) or channel(i, 2, seed)
            assertEquals(expected, pixels.bitmap.getColor(x, y), "pixel ($x, $y) after write $seed")
        }
    }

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

private fun heapBytes(skiko: JsAny): Int = js("skiko.wasmExports.memory.buffer.byteLength")

