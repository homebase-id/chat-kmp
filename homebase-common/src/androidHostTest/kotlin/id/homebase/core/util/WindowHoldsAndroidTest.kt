package id.homebase.core.util

import android.app.Activity
import android.app.Dialog
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WindowHoldsAndroidTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var sets = 0
    private var restores = 0
    private val holds = WindowHolds(set = { sets++ }, restore = { restores++ })

    private fun endFrame() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun aHolderHandingOverInOneFrameNeitherRestoresNorSetsAgain() {
        holds.hold(activity.window)
        holds.release(activity.window)
        holds.hold(activity.window)
        endFrame()
        assertEquals(1, sets)
        assertEquals(0, restores)

        holds.release(activity.window)
        endFrame()
        assertEquals(1, restores)
    }

    @Test
    fun theLastOfTwoHoldersRestoresOnceAtTheEndOfTheFrame() {
        holds.hold(activity.window)
        holds.hold(activity.window)
        holds.release(activity.window)
        endFrame()
        assertEquals(0, restores)
        holds.release(activity.window)
        assertEquals(0, restores)
        endFrame()
        assertEquals(1, sets)
        assertEquals(1, restores)
    }

    @Test
    fun aWindowAlreadyDetachedRestoresAtOnce() {
        val window = Dialog(activity).window!!
        holds.hold(window)
        holds.release(window)
        assertEquals(1, restores)
    }
}
