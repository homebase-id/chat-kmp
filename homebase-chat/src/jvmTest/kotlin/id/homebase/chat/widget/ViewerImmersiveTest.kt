package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.SystemBarsRegistry
import id.homebase.core.ui.ViewerPresence
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ViewerImmersiveTest {

    @Test
    fun `backdrop is black while the chrome is hidden and the theme surface while shown`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var showUI by mutableStateOf(true)
        var backdrop = Color.Unspecified
        var surface = Color.Unspecified
        setContent {
            HomebaseTheme(darkTheme = false) {
                surface = MaterialTheme.colorScheme.surface
                backdrop = viewerBackdrop(showUI, systemBars = bars)
            }
        }
        waitForIdle()
        assertEquals(surface, backdrop)

        showUI = false
        waitForIdle()
        assertEquals(Color.Black, backdrop)

        showUI = true
        waitForIdle()
        assertEquals(surface, backdrop)
    }

    @Test
    fun `system bars are requested hidden exactly while the chrome is hidden`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var showUI by mutableStateOf(true)
        setContent { HomebaseTheme(darkTheme = false) { viewerBackdrop(showUI, systemBars = bars) } }
        waitForIdle()
        assertFalse(bars.hidden.value)

        showUI = false
        waitForIdle()
        assertTrue(bars.hidden.value)

        showUI = true
        waitForIdle()
        assertFalse(bars.hidden.value)
    }

    @Test
    fun `leaving the viewer with the chrome hidden releases the bars`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var present by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) { if (present) viewerBackdrop(false, systemBars = bars) }
        }
        waitForIdle()
        assertTrue(bars.hidden.value)

        present = false
        waitForIdle()
        assertFalse(bars.hidden.value)
    }

    @Test
    fun `bars stay hidden until the last of several viewers sharing state is gone`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var first by mutableStateOf(true)
        var second by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) {
                if (first) viewerBackdrop(false, systemBars = bars)
                if (second) viewerBackdrop(false, systemBars = bars)
            }
        }
        waitForIdle()
        assertTrue(bars.hidden.value)

        first = false
        waitForIdle()
        assertTrue(bars.hidden.value)

        second = false
        waitForIdle()
        assertFalse(bars.hidden.value)
    }

    @Test
    fun `a neighbouring or closing viewer does not hold the bars hidden`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var mayHide by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) { viewerBackdrop(false, barsMayHide = mayHide, systemBars = bars) }
        }
        waitForIdle()
        assertTrue(bars.hidden.value)

        mayHide = false
        waitForIdle()
        assertFalse(bars.hidden.value)
    }

    @Test
    fun `an open viewer tells the app shell to leave the bottom inset to it`() = runComposeUiTest {
        var present by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) { if (present) viewerBackdrop(true, systemBars = SystemBarsRegistry()) }
        }
        waitForIdle()
        assertTrue(ViewerPresence.open.value)

        present = false
        waitForIdle()
        assertFalse(ViewerPresence.open.value)
    }

    @Test
    fun `the shell keeps leaving the inset to the viewer until the last viewer is gone`() = runComposeUiTest {
        var first by mutableStateOf(true)
        var second by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) {
                if (first) viewerBackdrop(true, systemBars = SystemBarsRegistry())
                if (second) viewerBackdrop(true, systemBars = SystemBarsRegistry())
            }
        }
        waitForIdle()
        first = false
        waitForIdle()
        assertTrue(ViewerPresence.open.value)

        second = false
        waitForIdle()
        assertFalse(ViewerPresence.open.value)
    }

    @Test
    fun `swapping one viewer page for another keeps the bars hidden`() = runComposeUiTest {
        val bars = SystemBarsRegistry()
        var page by mutableStateOf(0)
        setContent {
            HomebaseTheme(darkTheme = false) { key(page) { viewerBackdrop(false, systemBars = bars) } }
        }
        waitForIdle()
        page = 1
        waitForIdle()
        assertTrue(bars.hidden.value)
    }

    @Test
    fun `a bottom bar with nothing to show is not laid out`() {
        assertFalse(hasBottomChrome(caption = "", payloadCount = 1, canShare = false))
        assertFalse(hasBottomChrome(caption = "  ", payloadCount = 1, canShare = false))
        assertTrue(hasBottomChrome(caption = "hi", payloadCount = 1, canShare = false))
        assertTrue(hasBottomChrome(caption = "", payloadCount = 2, canShare = false))
        assertTrue(hasBottomChrome(caption = "", payloadCount = 1, canShare = true))
        assertTrue(hasBottomChrome(caption = "", payloadCount = 1, canShare = false, hasActions = true))
    }
}
