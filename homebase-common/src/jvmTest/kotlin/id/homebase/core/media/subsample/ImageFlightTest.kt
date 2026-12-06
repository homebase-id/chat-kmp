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
import androidx.compose.ui.unit.Dp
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
        repeat(30) {
            mainClock.advanceTimeBy(16)
            assertTrue(count(viewer) > 0 || redPixels() > 0, "neither copy is drawn as the flight lands")
        }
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
        repeat(40) {
            mainClock.advanceTimeBy(16)
            val flying = count(viewer) > 0
            if (flying) assertEquals(0, redPixels(), "the tile shows while the viewer's copy is still in the air")
            assertTrue(flying || redPixels() > 0, "neither copy is drawn")
        }
        mainClock.advanceTimeBy(FLIGHT_MS * 3)
        assertTrue(redPixels() > 0, "the tile is back once it lands")
        assertEquals(0, count(viewer))
    }

    @Test
    fun `a photo flying from a round tile starts round and lands square, both ways`() = runDesktopComposeUiTest(200, 400) {
        var open by mutableStateOf(false)
        var round by mutableStateOf(true)
        mainClock.autoAdvance = false
        // A tile far wider than any fixed corner radius, so only a radius that scales with it rounds it.
        setContent { Screens(open, roundTile = round, tileSize = 150.dp) }
        mainClock.advanceTimeBy(64)

        open = true
        mainClock.advanceTimeBy(32)
        assertTrue(viewerFill() < 0.85f, "leaving the tile it is round: ${viewerFill()}")
        mainClock.advanceTimeBy(FLIGHT_MS * 3)
        assertTrue(viewerFill() > 0.97f, "landed it is square: ${viewerFill()}")

        open = false
        mainClock.advanceTimeBy(FLIGHT_MS - 32)
        assertTrue(viewerFill() < 0.85f, "reaching the tile it is round again: ${viewerFill()}")
        mainClock.advanceTimeBy(FLIGHT_MS * 3)

        round = false
        open = true
        mainClock.advanceTimeBy(32)
        assertTrue(viewerFill() > 0.97f, "from a square tile it stays square: ${viewerFill()}")
    }

    @Composable
    private fun Screens(open: Boolean, roundTile: Boolean = false, tileSize: Dp = 50.dp) {
        SharedTransitionLayout {
            AnimatedContent(open, transitionSpec = { viewerOverScreen(opening = targetState) }) { viewing ->
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (viewing) {
                        FlightStandIn(aspect = 1f, "photo", this@SharedTransitionLayout, this@AnimatedContent, shows = true, roundTile = roundTile) {
                            Box(Modifier.fillMaxSize().background(viewer))
                        }
                    } else {
                        Box(
                            Modifier.size(tileSize)
                                .fullScreenImageSharedBounds("photo", this@SharedTransitionLayout, this@AnimatedContent)
                                .background(tile),
                        )
                    }
                }
            }
        }
    }

    // The viewer's copy over its bounding box: a circle fills about 0.79 of it, a square all of it.
    private fun ComposeUiTest.viewerFill(): Float {
        val pixels = onRoot().captureToImage().toPixelMap()
        var n = 0
        var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) if (pixels[x, y].blue > 0.5f && pixels[x, y].red < 0.2f) {
            n++
            minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
        }
        return if (n == 0) 0f else n.toFloat() / ((maxX - minX + 1) * (maxY - minY + 1))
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
