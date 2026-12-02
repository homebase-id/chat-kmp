package id.homebase.core.media.subsample

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ZoomableSubSamplingImageFadeTest {

    @Test
    fun fadeFramesDoNotRecomposeTheReaderOfSettled() = runComposeUiTest {
        var alpha by mutableFloatStateOf(0f)
        var compositions = 0
        var lastSettled = false
        setContent {
            val settled by rememberFadeSettled(alphaProvider = { alpha }, animatedVisibilityScope = null)
            compositions++
            lastSettled = settled
        }
        waitForIdle()
        val baseline = compositions

        for (frame in listOf(0.1f, 0.4f, 0.7f, 0.95f)) {
            alpha = frame
            waitForIdle()
        }
        assertEquals(baseline, compositions, "intermediate fade frames recomposed the viewer")
        assertEquals(false, lastSettled)

        alpha = 1f
        waitForIdle()
        assertEquals(baseline + 1, compositions)
        assertEquals(true, lastSettled)
    }
}
