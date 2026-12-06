package id.homebase.core.media.subsample

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.core.HomebaseConstants
import id.homebase.core.ui.viewerOverScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class ImageFlightTest {

    private val tile = Color.Red
    private val viewer = Color.Blue

    @Test
    fun `only the viewer's end is drawn while a photo flies, and the tile is back once it lands`() = runDesktopComposeUiTest(200, 400) {
        var open by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent { Screens(open) }
        mainClock.advanceTimeBy(64)
        assertTrue(redPixels() > 0, "the tile shows at rest")

        open = true
        mainClock.advanceTimeBy(FLIGHT_MS / 2)
        assertEquals(0, redPixels(), "no trace of the tile in the opening flight")
        assertTrue(count(viewer) > 0, "the viewer's copy flies, opaque")
        mainClock.advanceTimeBy(FLIGHT_MS * 3)

        open = false
        mainClock.advanceTimeBy(FLIGHT_MS / 2)
        assertEquals(0, redPixels(), "no trace of the tile in the closing flight")
        assertTrue(count(viewer) > 0, "the viewer's copy flies back, opaque")
        mainClock.advanceTimeBy(FLIGHT_MS * 3)
        assertTrue(redPixels() > 0, "the tile is back once it lands")
        assertEquals(0, count(viewer))
    }

    @Test
    fun `a flight turned round mid-air keeps the tile hidden until it lands, however long that takes`() = runDesktopComposeUiTest(200, 400) {
        var open by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent { Screens(open) }
        mainClock.advanceTimeBy(64)

        open = true
        mainClock.advanceTimeBy(FLIGHT_MS / 3)
        open = false
        // Past the flight's own duration, counted from the turn: the tile must wait for the landing, not for a clock.
        var sawViewerLate = false
        repeat(40) {
            mainClock.advanceTimeBy(16)
            val flying = count(viewer) > 0
            if (flying) assertEquals(0, redPixels(), "the tile shows while the viewer's copy is still in the air")
            if (flying && it * 16 > FLIGHT_MS / 3) sawViewerLate = true
        }
        mainClock.advanceTimeBy(FLIGHT_MS * 3)
        assertTrue(redPixels() > 0, "the tile is back once it lands")
        assertEquals(0, count(viewer))
        assertTrue(sawViewerLate, "the turned flight was sampled while it ran")
    }

    @Composable
    private fun Screens(open: Boolean) {
        SharedTransitionLayout {
            AnimatedContent(open, transitionSpec = { viewerOverScreen(opening = targetState) }) { viewing ->
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (viewing) {
                        FlightStandIn(aspect = 1f, "photo", this@SharedTransitionLayout, this@AnimatedContent, shows = true) {
                            Box(Modifier.fillMaxSize().background(viewer))
                        }
                    } else {
                        Box(
                            Modifier.size(50.dp)
                                .fullScreenImageSharedBounds("photo", this@SharedTransitionLayout, this@AnimatedContent)
                                .background(tile),
                        )
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.count(color: Color) = pixels { it == color }

    // Any red at all: a half-faded tile counts.
    private fun ComposeUiTest.redPixels() = pixels { it.red > 0.05f }

    private fun ComposeUiTest.pixels(matches: (Color) -> Boolean): Int {
        val pixels = onRoot().captureToImage().toPixelMap()
        var n = 0
        for (y in 0 until pixels.height step 4) for (x in 0 until pixels.width step 4) if (matches(pixels[x, y])) n++
        return n
    }
}

private const val FLIGHT_MS = HomebaseConstants.Animation.CHAT_IMAGE_FULL_SCREEN_TRANSITION_DURATION.toLong()
