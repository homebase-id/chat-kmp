package id.homebase.photobase.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Two 96 dp white tiles side by side, the second with the marks' glows: a white photo is the hardest for a white mark.
@OptIn(ExperimentalTestApi::class)
class TileMarkGlowTest {

    private fun ComposeUiTest.tiles(direction: LayoutDirection = LayoutDirection.Ltr, strength: Float = 1f): PixelMap {
        setContent {
            HomebaseTheme(darkTheme = true, followsSystemTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalLayoutDirection provides direction) {
                    Row(Modifier.testTag("tiles")) {
                        Box(Modifier.size(96.dp).background(Color.White))
                        Box(Modifier.size(96.dp).background(Color.White)) {
                            // The selection mark's and the heart's boxes, as the tile pads them.
                            Box(Modifier.align(Alignment.TopStart).startCornerGlow(top = true, strength = strength).size(30.dp))
                            Box(Modifier.align(Alignment.BottomStart).startCornerGlow(top = false).size(26.dp))
                        }
                    }
                }
            }
        }
        return onNodeWithTag("tiles").captureToImage().toPixelMap()
    }

    private fun whiteOn(pixel: Color): Float = 1.05f / (pixel.luminance() + 0.05f)

    @Test
    fun whiteMarksReadOnAWhitePhoto() = runComposeUiTest {
        val px = tiles()
        // The ring's far arc (26 dp from the corner along each edge) and the heart's far edge (22 dp).
        listOf(96 + 26 to 15, 96 + 15 to 26, 96 + 22 to 96 - 13, 96 + 13 to 96 - 22).forEach { (x, y) ->
            assertTrue(whiteOn(px[x, y]) >= 3f, "white on ($x, $y) is ${whiteOn(px[x, y])}:1")
        }
    }

    @Test
    fun theGlowStaysInItsOwnTile() = runComposeUiTest {
        val px = tiles()
        (0 until 96).forEach { y -> assertEquals(Color.White, px[95, y], "the neighbour's edge at $y") }
        assertEquals(Color.White, px[96 + 48, 48], "the tile's middle")
        assertEquals(Color.White, px[96 + 90, 6], "its other top corner")
    }

    @Test
    fun rightToLeftTheGlowIsInTheMirroredCorner() = runComposeUiTest {
        // Mirrored, the marked tile is the left one and its start corner is its right.
        val px = tiles(LayoutDirection.Rtl)
        assertTrue(whiteOn(px[96 - 15, 15]) >= 3f, "the start corner")
        assertEquals(Color.White, px[6, 6], "the end corner")
        assertEquals(Color.White, px[96, 6], "the neighbour")
    }

    @Test
    fun aPickedTilesMarkHasNoGlow() = runComposeUiTest {
        val px = tiles(strength = 0f)
        assertEquals(Color.White, px[96 + 6, 6])
    }
}
