package id.homebase.api.video

import android.graphics.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmrPosterShrinkTest {

    @Test
    fun anEightKFrameIsCappedAt4096WhateverTheMode() {
        val frame = Bitmap.createBitmap(7680, 4320, Bitmap.Config.ARGB_8888)
        var outSize: Pair<Int, Int>? = null
        val poster = frame.shrunkForPoster { _, out -> outSize = out.width to out.height }
        assertEquals(4096 to 2304, poster.width to poster.height)
        assertEquals(4096 to 2304, outSize)
    }

    @Test
    fun aFrameUnderTheCapIsReturnedAsIs() {
        val frame = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        assertSame(frame, frame.shrunkForPoster { _, _ -> error("no resize expected") })
    }

    @Test
    fun theArgb8888CopyOfANonArgbFrameIsRecycledAfterTheResize() {
        val frame = Bitmap.createBitmap(7680, 4320, Bitmap.Config.RGB_565)
        var copy: Bitmap? = null
        frame.shrunkForPoster { src, _ -> copy = src }
        val c = copy!!
        assertEquals(Bitmap.Config.ARGB_8888, c.config)
        assertTrue(c.isRecycled)
        assertTrue(frame.isRecycled)
    }

    @Test
    fun anArgbFrameIsNotCopied() {
        val frame = Bitmap.createBitmap(7680, 4320, Bitmap.Config.ARGB_8888)
        var src: Bitmap? = null
        frame.shrunkForPoster { s, _ -> src = s }
        assertSame(frame, src)
    }
}
