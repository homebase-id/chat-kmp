package id.homebase.chat.widget

import kotlin.test.Test
import kotlin.test.assertEquals

class MotionCrossFadeTest {

    /** How much of the clip and of the photo is seen, with the top layer drawn over an opaque bottom one. */
    private fun seen(clipShown: Float, clipAbovePage: Boolean): Pair<Float, Float> {
        val photo = photoAlpha({ clipShown }, clipAbovePage)
        val clip = clipAlpha({ clipShown }, clipAbovePage)
        return if (clipAbovePage) clip to photo * (1f - clip) else clip * (1f - photo) to photo
    }

    @Test
    fun theClipIsSeenAtItsShareWhicheverLayerIsOnTop() {
        for (step in 0..10) {
            val shown = step / 10f
            for (above in listOf(false, true)) {
                val (clip, photo) = seen(shown, above)
                assertEquals(shown, clip, 1e-6f, "clip at $shown, above page: $above")
                assertEquals(1f - shown, photo, 1e-6f, "photo at $shown, above page: $above")
            }
        }
    }
}
