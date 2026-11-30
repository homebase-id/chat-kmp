package id.homebase.core.ui.screens.banner

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TopBannerHostTest {
    // A desktop has no status bar; the content's own top inset stands in for it, and the host consumes from every inset alike.
    private val inset = 40.dp

    @Test
    fun theContentIsNeverPaddedTwiceNorLeftUnderTheInsetWhileTheBannerComesAndGoes() = runComposeUiTest {
        var shown by mutableStateOf(false)
        setContent {
            MaterialTheme {
                TopBannerHost(visible = shown, banner = { modifier -> Box(modifier.fillMaxWidth().height(100.dp)) }) {
                    Box(Modifier.fillMaxSize().testTag("content")) {
                        Box(Modifier.windowInsetsPadding(WindowInsets(top = inset)).size(10.dp).testTag("inner"))
                    }
                }
            }
        }
        val insetPx = with(density) { inset.toPx() }
        fun top(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
        fun assertEachFrame(frames: Int) = repeat(frames) { frame ->
            mainClock.advanceTimeByFrame()
            val bannerHeight = top("content")
            assertEquals(max(bannerHeight, insetPx), top("inner"), 1f, "frame $frame, banner $bannerHeight px")
        }

        mainClock.autoAdvance = false
        assertEquals(insetPx, top("inner"), 1f)
        shown = true
        assertEachFrame(60)
        assertEquals(with(density) { 100.dp.toPx() }, top("inner"), 1f)
        shown = false
        assertEachFrame(60)
        assertEquals(insetPx, top("inner"), 1f)
    }
}
